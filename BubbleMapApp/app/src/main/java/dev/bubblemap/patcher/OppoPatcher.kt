package dev.bubblemap.patcher

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.android.apksig.ApkSigner
import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.xml.ResXmlElement
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Magisk-style patcher: takes the OPPO Bubble app (installed from Google Play, or APK / APKS / XAPK files the user
 * picks), patches it so its live preview can show BubbleMap, and signs it with the on-device PatchKey.
 * Runs entirely on the phone; nothing is uploaded or redistributed.
 */
class OppoPatcher(private val ctx: Context, private val log: (String) -> Unit) {

    private val work = File(ctx.cacheDir, "patch").apply { mkdirs() }
    private val splits = File(work, "splits")
    val output = File(ctx.filesDir, "patched/OPPO-Bubble-for-BubbleMap.apk")

    /** Copies base.apk + split APKs of the installed com.oplus.ebadge. */
    fun collectInstalled(): String {
        resetSplits()
        val ai = ctx.packageManager.getApplicationInfo(PatchKey.TARGET, 0)
        val info = ctx.packageManager.getPackageInfo(PatchKey.TARGET, 0)
        val files = listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
        files.forEach { path -> File(path).copyTo(File(splits, File(path).name), overwrite = true) }
        log("Source: installed ${PatchKey.TARGET} ${info.versionName} (${files.size} APK files)")
        return info.versionName ?: "?"
    }

    /** Copies picked .apk files, or extracts the APKs inside .apks / .xapk / .apkm bundles. */
    fun collectFromUris(uris: List<Uri>) {
        resetSplits()
        var n = 0
        for (uri in uris) {
            val name = displayName(uri) ?: "file$n.apk"
            ctx.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "can't open $name" }
                if (name.endsWith(".apk", ignoreCase = true)) {
                    File(splits, uniqueName(name)).outputStream().use { input.copyTo(it) }
                    n++
                } else {
                    ZipInputStream(input).use { zip ->
                        while (true) {
                            val e = zip.nextEntry ?: break
                            if (!e.isDirectory && e.name.endsWith(".apk", ignoreCase = true)) {
                                File(splits, uniqueName(File(e.name).name)).outputStream().use { zip.copyTo(it) }
                                n++
                            }
                        }
                    }
                }
            }
        }
        check(n > 0) { "No APK files in the selection" }
        log("Source: $n APK file(s) you picked")
    }

    /** Test hook: APKs pushed into this app's external files dir (adb push … /sdcard/Android/data/dev.bubblemap/files/src). */
    fun collectFromDir(dir: File) {
        val root = requireNotNull(ctx.getExternalFilesDir(null)).canonicalFile
        require(dir.canonicalFile.startsWith(root)) { "Only folders inside ${root.path}" }
        resetSplits()
        val apks = dir.listFiles { f -> f.name.endsWith(".apk") }.orEmpty()
        check(apks.isNotEmpty()) { "No APKs in ${dir.path}" }
        apks.forEach { it.copyTo(File(splits, it.name), overwrite = true) }
        log("Source: ${apks.size} APK file(s) from ${dir.name}/")
    }

    /** Builds and signs the patched APK into [output]. */
    fun build() {
        val apks = splits.listFiles { f -> f.name.endsWith(".apk") }?.toList().orEmpty()
        check(apks.isNotEmpty()) { "No APKs to patch" }

        log("Merging ${apks.size} APK file(s)…")
        val module: ApkModule = if (apks.size == 1) ApkModule.loadApkFile(apks[0]) else {
            ApkBundle().run {
                loadApkDirectory(splits, false)
                mergeModules()
            }
        }
        val manifest = module.androidManifest
        check(manifest.packageName == PatchKey.TARGET) { "This is ${manifest.packageName}, not the OPPO Bubble app" }
        cleanSplitManifest(module)

        log("Patching code…")
        val applied = mutableSetOf<String>()
        val patchedClasses = mutableListOf<com.android.tools.smali.dexlib2.iface.ClassDef>()
        val dexNames = module.inputSources.map { it.alias }.filter { DEX.matches(it) }.sortedBy { dexIndex(it) }
        for (name in dexNames) {
            val bytes = module.getInputSource(name).openStream().use { it.readBytes() }
            val r = DexPatches.patchDex(bytes)
            if (r.classes.isNotEmpty()) {
                log("  $name: ${r.applied.distinct().joinToString()}")
                applied += r.applied
                patchedClasses += r.classes
            }
        }
        val missing = DexPatches.REQUIRED - applied
        check(missing.isEmpty()) { "This OPPO app version isn't supported yet (not found: ${missing.joinToString()})" }

        log("Adding BubbleHook…")
        val own = ZipFile(ctx.applicationInfo.sourceDir).use { z ->
            z.entries().toList().filter { DEX.matches(it.name) }.map { e -> z.getInputStream(e).use { it.readBytes() } }
        }
        patchedClasses += DexPatches.hookClasses(own)
        // Shift classes.dex → classes2.dex, … (highest first), then the patch dex becomes classes.dex.
        for (name in dexNames.sortedByDescending { dexIndex(it) }) {
            val src = module.removeInputSource(name) ?: continue
            src.alias = "classes${dexIndex(name) + 1}.dex"
            module.add(src)
        }
        module.add(ByteInputSource(DexPatches.writeShadowDex(patchedClasses), "classes.dex"))
        log("  classes.dex: ${patchedClasses.size} patched/hook classes (originals shadowed)")

        log("Letting it find BubbleMap…")
        addQueriesPackage(module, ctx.packageName)
        module.setExtractNativeLibs(true)
        module.refreshManifest()

        val unsigned = File(work, "unsigned.apk")
        log("Writing APK…")
        module.writeApk(unsigned)

        log("Signing with this phone's BubbleMap key…")
        val (key, cert) = PatchKey.get()
        output.parentFile?.mkdirs()
        val signer = ApkSigner.SignerConfig.Builder("BUBBLEMAP", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(signer))
            .setInputApk(unsigned)
            .setOutputApk(output)
            .setMinSdkVersion(31)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
        unsigned.delete()
        log("Done: ${output.name} (${output.length() / 1024 / 1024} MB)")
    }

    /** Merged split APKs: drop the "splits required" markers Google Play adds. */
    private fun cleanSplitManifest(module: ApkModule) {
        val manifest = module.androidManifest
        val root = manifest.manifestElement
        val app = manifest.applicationElement
        // By resource id: names of framework attributes may be stripped from the binary XML string pool.
        for ((attr, id) in listOf("isSplitRequired" to 0x01010591, "requiredSplitTypes" to 0x0101064e, "splitTypes" to 0x0101064f)) {
            root.removeAttributesWithId(id)
            app?.removeAttributesWithId(id)
            root.removeAttributesWithName(attr)
            app?.removeAttributesWithName(attr)
        }
        val playMeta = setOf("com.android.vending.splits", "com.android.vending.splits.required", "com.android.vending.derived.apk.id")
        app?.removeElementsIf { e ->
            val el = e as ResXmlElement
            el.name == "meta-data" && el.searchAttributeByResourceId(ANDROID_NAME)?.valueAsString in playMeta
        }
    }

    /** <queries><package android:name="dev.bubblemap"/></queries> so the OPPO app can bind BubbleMap (Android 11+). */
    private fun addQueriesPackage(module: ApkModule, pkg: String) {
        val root = module.androidManifest.manifestElement
        val queries = root.getElement("queries") ?: root.newElement("queries")
        @Suppress("UNCHECKED_CAST")
        val present = (queries.listElements("package") as List<ResXmlElement>)
            .any { it.searchAttributeByResourceId(ANDROID_NAME)?.valueAsString == pkg }
        if (!present) queries.newElement("package").getOrCreateAndroidAttribute("name", ANDROID_NAME).setValueAsString(pkg)
    }

    private fun resetSplits() {
        splits.deleteRecursively()
        splits.mkdirs()
    }

    private fun uniqueName(name: String): String {
        var n = name
        var i = 1
        while (File(splits, n).exists()) n = "${i++}_$name"
        return n
    }

    private fun displayName(uri: Uri): String? =
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun dexIndex(name: String) = name.removePrefix("classes").removeSuffix(".dex").ifEmpty { "1" }.toInt()

    private companion object {
        val DEX = Regex("""classes\d*\.dex""")
        const val ANDROID_NAME = 0x01010003
    }
}
