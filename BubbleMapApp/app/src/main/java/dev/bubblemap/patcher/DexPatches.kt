package dev.bubblemap.patcher

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.builder.BuilderInstruction
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool

/**
 * Byte-code patches for com.oplus.ebadge. Targets are found by what they do (API calls, strings, source file
 * names), not by obfuscated class names, so the patcher keeps working across OPPO app updates.
 * Same patches as patch/apply_patches.py (PC route); see the README for what each one is for.
 */
object DexPatches {
    private const val HOOK = "Ldev/bubblemap/hook/BubbleHook;"
    private const val MP = "Landroid/media/projection/MediaProjection;"
    private const val MP_CB = "Landroid/media/projection/MediaProjection\$Callback;"
    private const val HANDLER = "Landroid/os/Handler;"
    private const val VD = "Landroid/hardware/display/VirtualDisplay;"
    private const val CAST_SERVICE = "Lcom/oplus/interconnect/cameracast/internal/BadgeScreenCastService;"
    private const val VIDEO_CODEC = "Lcom/oplus/interconnect/cameracast/internal/BadgeScreenVideoCodec;"

    /** Patch names that must all be applied for a working build. */
    val REQUIRED = listOf("capture", "callback", "screen-off", "viewfinder", "self-check")

    class Result(val classes: List<ClassDef>, val applied: List<String>)

    /**
     * Finds and patches the target classes in one classesN.dex. Only the patched classes are returned: they go
     * into a small dex placed FIRST (classes.dex), which shadows the originals - the runtime takes the first
     * definition of a class in dex order (the classic hot-fix technique). Rewriting the whole OPPO dex instead
     * needs hundreds of MB of heap.
     */
    fun patchDex(bytes: ByteArray): Result {
        val dex = DexBackedDexFile(Opcodes.forApi(31), bytes)
        val applied = mutableListOf<String>()
        val patched = mutableListOf<ClassDef>()
        for (cls in dex.classes) {
            val (p, names) = patchClass(cls)
            if (p != null) {
                patched += p
                applied += names
            }
        }
        return Result(patched, applied)
    }

    /** The BubbleHook classes, from BubbleMap's own dex files. */
    fun hookClasses(appDexes: List<ByteArray>): List<ClassDef> {
        val hook = appDexes.flatMap { b ->
            DexBackedDexFile(Opcodes.forApi(31), b).classes.filter { it.type.startsWith("Ldev/bubblemap/hook/BubbleHook") }
        }
        check(hook.any { it.type == HOOK }) { "BubbleHook not found in BubbleMap's own APK" }
        return hook
    }

    /** One small dex: the patched OPPO classes + BubbleHook. */
    fun writeShadowDex(classes: List<ClassDef>): ByteArray = write(Opcodes.forApi(31), classes)

    private fun write(opcodes: Opcodes, classes: Collection<ClassDef>): ByteArray {
        val store = MemoryDataStore()
        DexPool.writeTo(store, ImmutableDexFile(opcodes, classes))
        return store.data
    }

    private fun patchClass(cls: ClassDef): Pair<ClassDef?, List<String>> {
        val names = mutableListOf<String>()
        var any = false
        val methods = cls.methods.map { m ->
            val impl = m.implementation ?: return@map m
            val p = when {
                cls.type == CAST_SERVICE -> patchCapture(impl, names)
                isScreenOffReceiver(cls, m, impl) -> patchScreenOff(m, impl)?.also { names += "screen-off" }
                isViewfinderSetter(m, impl) -> patchViewfinder(impl)?.also { names += "viewfinder" }
                isSelfCheck(cls, m, impl) -> {
                    names += "self-check"
                    ImmutableMethodImplementation(
                        impl.registerCount, listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)), emptyList(), emptyList(),
                    )
                }
                else -> null
            }
            if (p == null) m else {
                any = true
                ImmutableMethod(m.definingClass, m.name, m.parameters, m.returnType, m.accessFlags, m.annotations, m.hiddenApiRestrictions, p)
            }
        }
        if (!any) return null to emptyList()
        return ImmutableClassDef(
            cls.type, cls.accessFlags, cls.superclass, cls.interfaces, cls.sourceFile, cls.annotations,
            cls.staticFields, cls.instanceFields, methods.filter { isDirect(it) }, methods.filterNot { isDirect(it) },
        ) to names
    }

    private fun isDirect(m: Method): Boolean =
        m.accessFlags and (0x8 /*static*/ or 0x2 /*private*/ or 0x10000 /*constructor*/) != 0

    // ---- 1 + 1b: BadgeScreenCastService: screen capture and its callback go through BubbleHook ----

    private fun patchCapture(impl: MethodImplementation, names: MutableList<String>): MethodImplementation? {
        if (impl.instructions.none { (it as? ReferenceInstruction)?.reference.let { r -> r is MethodReference && r.definingClass == MP } }) return null
        val mut = MutableMethodImplementation(impl)
        var changed = false
        mut.instructions.toList().forEachIndexed { i, ins ->
            val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: return@forEachIndexed
            if (ref.definingClass != MP) return@forEachIndexed
            if (ref.name == "createVirtualDisplay" && ref.parameterTypes.size == 8 && ins is Instruction3rc) {
                val hook = ImmutableMethodReference(HOOK, "createVirtualDisplay", listOf(MP) + ref.parameterTypes.map { it.toString() }, VD)
                mut.replaceInstruction(i, BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, ins.startRegister, ins.registerCount, hook))
                names += "capture"
                changed = true
            } else if (ref.name == "registerCallback" && ref.parameterTypes.map { it.toString() } == listOf(MP_CB, HANDLER)) {
                val hook = ImmutableMethodReference(HOOK, "registerCallback", listOf(MP, MP_CB, HANDLER), "V")
                val new: BuilderInstruction = when (ins) {
                    is Instruction35c -> BuilderInstruction35c(Opcode.INVOKE_STATIC, 3, ins.registerC, ins.registerD, ins.registerE, 0, 0, hook)
                    is Instruction3rc -> BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, ins.startRegister, 3, hook)
                    else -> return@forEachIndexed
                }
                mut.replaceInstruction(i, new)
                names += "callback"
                changed = true
            }
        }
        return if (changed) mut else null
    }

    // ---- 5: CameraPreviewViewModel's SCREEN_OFF receiver returns early while BubbleMap draws ----

    private fun isScreenOffReceiver(cls: ClassDef, m: Method, impl: MethodImplementation) =
        cls.superclass == "Landroid/content/BroadcastReceiver;" && cls.type.startsWith("Lcom/oplus/ebadge/camera/") &&
            m.name == "onReceive" && impl.instructions.any { strOf(it) == "android.intent.action.SCREEN_OFF" }

    private fun patchScreenOff(m: Method, impl: MethodImplementation): MethodImplementation? {
        val paramRegs = 1 + m.parameterTypes.size // this + two object params
        if (impl.registerCount - paramRegs < 1 || impl.registerCount > 255) return null // need a free local (v0)
        val mut = MutableMethodImplementation(impl)
        val cont = mut.newLabelForIndex(0)
        val check = ImmutableMethodReference(HOOK, "ignoreScreenOff", emptyList(), "Z")
        mut.addInstruction(0, BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, check))
        mut.addInstruction(1, BuilderInstruction11x(Opcode.MOVE_RESULT, 0))
        mut.addInstruction(2, BuilderInstruction21t(Opcode.IF_EQZ, 0, cont))
        mut.addInstruction(3, BuilderInstruction10x(Opcode.RETURN_VOID))
        return mut
    }

    // ---- 6: renderer's "a camera is open" switch is filtered by BubbleHook.viewfinder ----

    /** BadgeScreenFrameRenderer (R8 strips its name): the (Z)Z setter that recomputes BadgeScreenVideoCodec's crop offset. */
    private fun isViewfinderSetter(m: Method, impl: MethodImplementation) =
        m.parameterTypes.map { it.toString() } == listOf("Z") && m.returnType == "Z" && m.accessFlags and 0x8 == 0 &&
            impl.instructions.any {
                val r = (it as? ReferenceInstruction)?.reference as? MethodReference
                r != null && r.definingClass == VIDEO_CODEC && r.returnType == "Lkotlin/Pair;" &&
                    r.parameterTypes.joinToString("") { p -> p.toString() } == "FFIZZ"
            }

    private fun patchViewfinder(impl: MethodImplementation): MethodImplementation? {
        val p1 = impl.registerCount - 1 // instance method, one boolean parameter: p0 = this, p1 = the flag
        if (p1 > 255) return null
        val mut = MutableMethodImplementation(impl)
        val filter = ImmutableMethodReference(HOOK, "viewfinder", listOf("Z"), "Z")
        mut.addInstruction(0, BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, p1, 1, filter))
        mut.addInstruction(1, BuilderInstruction11x(Opcode.MOVE_RESULT, p1))
        return mut
    }

    // ---- 4: EnvChecker - SHA-1 of the signing cert vs OPPO's keys, else kill the process ----

    private fun isSelfCheck(cls: ClassDef, m: Method, impl: MethodImplementation): Boolean {
        if (m.returnType != "V" || m.parameterTypes.map { it.toString() } != listOf("Landroid/content/Context;")) return false
        val readsSignatures = impl.instructions.any {
            val r = (it as? ReferenceInstruction)?.reference as? MethodReference
            r?.definingClass == "Landroid/content/pm/PackageManager;" && r.name == "getPackageInfo"
        }
        if (!readsSignatures) return false
        val strings = cls.methods.flatMap { mm -> mm.implementation?.instructions?.mapNotNull { strOf(it) } ?: emptyList() }
        return "EnvChecker" in strings && strings.any { it.startsWith("doOnCheckFailed") }
    }

    private fun strOf(i: Instruction): String? = ((i as? ReferenceInstruction)?.reference as? StringReference)?.string
}
