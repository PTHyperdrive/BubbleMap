package dev.bubblemap.patcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Uninstalls the Play Store copy (different signature) and installs the patched APK through the system
 * PackageInstaller; Android asks the user to confirm each step.
 */
object PatchInstaller {
    const val ACTION = "dev.bubblemap.PATCH_INSTALL_STATUS"

    /** Last result line for the UI. */
    val status = MutableStateFlow<String?>(null)

    /** Set when an uninstall succeeded and the install should follow automatically. */
    @Volatile var pendingInstall: File? = null

    fun uninstallOriginal(ctx: Context, then: File) {
        pendingInstall = then
        ctx.packageManager.packageInstaller.uninstall(PatchKey.TARGET, callback(ctx, OP_UNINSTALL))
    }

    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(PatchKey.TARGET)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            s.commit(callback(ctx, OP_INSTALL))
        }
        status.value = "Installing…"
    }

    private fun callback(ctx: Context, op: Int) = PendingIntent.getBroadcast(
        ctx, op, Intent(ctx, Receiver::class.java).setAction(ACTION).putExtra(EXTRA_OP, op),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).intentSender

    class Receiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val op = intent.getIntExtra(EXTRA_OP, OP_INSTALL)
            when (val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> if (op == OP_UNINSTALL) {
                    status.value = "Original app removed - installing the patched one…"
                    pendingInstall?.let { pendingInstall = null; install(ctx, it) }
                } else {
                    status.value = "✓ Patched OPPO Bubble app installed"
                }
                else -> {
                    pendingInstall = null
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "code $code"
                    status.value = (if (op == OP_UNINSTALL) "Uninstall" else "Install") + " failed: $msg"
                }
            }
        }
    }

    private const val EXTRA_OP = "op"
    private const val OP_INSTALL = 1
    private const val OP_UNINSTALL = 2
}
