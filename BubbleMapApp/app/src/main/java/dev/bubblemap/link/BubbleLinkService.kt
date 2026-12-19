package dev.bubblemap.link

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.view.Surface
import dev.bubblemap.StreamService
import dev.bubblemap.patcher.PatchKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What BubbleMap answers when the patched OPPO app asks where its preview frames should come from. */
sealed interface LinkResult {
    /** Not armed: OPPO app keeps its stock screen capture. */
    data object Stock : LinkResult

    /** We draw straight into OPPO's renderer surface. */
    data object Drawn : LinkResult

    /** OPPO's projection should mirror into [input] (our crop renderer) at [width]x[height]. */
    data class Mirror(val input: Surface, val width: Int, val height: Int, val dpi: Int) : LinkResult
}

/**
 * Bound by the patched com.oplus.ebadge (BubbleHook). Protected by a signature permission, so only
 * apps signed with the BubbleMap key can reach it. Wire format must match BubbleHook.java.
 */
class BubbleLinkService : Service() {

    private val main = Handler(Looper.getMainLooper())

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESCRIPTOR)
                return true
            }
            if (!callerTrusted()) {
                Log.w(TAG, "refused uid ${Binder.getCallingUid()}")
                return false
            }
            when (code) {
                ATTACH -> {
                    data.enforceInterface(DESCRIPTOR)
                    val w = data.readInt()
                    val h = data.readInt()
                    val dpi = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    // StreamService is bound by us in onCreate; give it a moment to exist on a cold start.
                    var waited = 0
                    while (StreamService.instance == null && waited < 2000) {
                        Thread.sleep(50)
                        waited += 50
                    }
                    val result = onMain { StreamService.instance?.attachBubble(surface, w, h, dpi) } ?: LinkResult.Stock
                    Log.i(TAG, "attach ${w}x$h dpi=$dpi -> $result")
                    reply?.writeNoException()
                    when (result) {
                        LinkResult.Stock -> reply?.writeInt(MODE_STOCK)
                        LinkResult.Drawn -> reply?.writeInt(MODE_DRAWN)
                        is LinkResult.Mirror -> reply?.apply {
                            writeInt(MODE_MIRROR)
                            writeInt(result.width)
                            writeInt(result.height)
                            writeInt(result.dpi)
                            result.input.writeToParcel(this, 0)
                        }
                    }
                    return true
                }
                DETACH -> {
                    data.enforceInterface(DESCRIPTOR)
                    main.post { StreamService.instance?.detachBubble() }
                    reply?.writeNoException()
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val trustedUids = HashSet<Int>()

    /**
     * Only the OPPO Bubble app signed by this phone's patch key (in-app patcher) or by BubbleMap's own key (PC
     * patcher) may hand us its preview surface.
     */
    private fun callerTrusted(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == android.os.Process.myUid()) return true
        synchronized(trustedUids) { if (uid in trustedUids) return true }
        val ok = packageManager.getPackagesForUid(uid)?.any { PatchKey.isTrustedCaller(this, it) } == true
        if (ok) synchronized(trustedUids) { trustedUids += uid }
        return ok
    }

    /** Keeps StreamService alive (created) while the OPPO app is bound, so auto-arm always finds it. */
    private val keepAlive = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    override fun onCreate() {
        super.onCreate()
        bindService(Intent(this, StreamService::class.java), keepAlive, BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        runCatching { unbindService(keepAlive) }
        super.onDestroy()
    }

    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var value: T? = null
        val latch = CountDownLatch(1)
        main.post {
            try {
                value = block()
            } catch (t: Throwable) {
                Log.e(TAG, "attach failed", t)
            } finally {
                latch.countDown()
            }
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
        return value
    }

    private companion object {
        const val TAG = "BubbleLink"
        const val DESCRIPTOR = "dev.bubblemap.link"
        const val ATTACH = IBinder.FIRST_CALL_TRANSACTION
        const val DETACH = IBinder.FIRST_CALL_TRANSACTION + 1
        const val MODE_STOCK = 0
        const val MODE_DRAWN = 1
        const val MODE_MIRROR = 2
    }
}
