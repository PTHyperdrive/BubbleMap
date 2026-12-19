package dev.bubblemap.patcher

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import dev.bubblemap.R
import java.util.concurrent.Executors

/** "Patch OPPO Bubble app" - Magisk-style: pick a source, patch on the phone, install. */
class PatchActivity : AppCompatActivity() {

    private val exec = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var patcher: OppoPatcher
    private lateinit var log: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var targetState: TextView
    private lateinit var installStatus: TextView
    private lateinit var btnInstalled: MaterialButton
    private lateinit var btnFile: MaterialButton
    private lateinit var btnInstall: MaterialButton
    private lateinit var btnSave: MaterialButton
    @Volatile private var busy = false
    private var demo = false
    private var demoTicks = 0

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) run { patcher.collectFromUris(uris) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_patch)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        log = findViewById(R.id.log)
        progress = findViewById(R.id.progress)
        targetState = findViewById(R.id.target_state)
        installStatus = findViewById(R.id.install_status)
        btnInstalled = findViewById(R.id.btn_from_installed)
        btnFile = findViewById(R.id.btn_from_file)
        btnInstall = findViewById(R.id.btn_install)
        btnSave = findViewById(R.id.btn_save)
        patcher = OppoPatcher(this) { line ->
            android.util.Log.i("BubblePatch", line)
            runOnUiThread { log.append(line + "\n") }
        }
        // Test hooks (debug builds): --es src_dir <dir inside files/> patches from there; --ez demo true freezes the UI.
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        demo = debuggable && intent.getBooleanExtra("demo", false)
        if (debuggable) intent.getStringExtra("src_dir")?.let { d -> run { patcher.collectFromDir(java.io.File(d)) } }

        btnInstalled.setOnClickListener { run { patcher.collectInstalled() } }
        btnFile.setOnClickListener { pick.launch(arrayOf("application/vnd.android.package-archive", "application/zip", "application/octet-stream")) }
        btnInstall.setOnClickListener { install() }
        btnSave.setOnClickListener { saveToDownloads() }
        if (patcher.output.exists()) setBuilt(true)
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresh)
    }

    override fun onPause() {
        ui.removeCallbacks(refresh)
        super.onPause()
    }

    private val refresh = object : Runnable {
        override fun run() {
            targetState.setText(
                when (PatchKey.targetState(this@PatchActivity)) {
                    PatchKey.TargetState.NOT_INSTALLED -> R.string.oppo_not_installed
                    PatchKey.TargetState.ORIGINAL -> R.string.oppo_original
                    PatchKey.TargetState.PATCHED -> R.string.oppo_patched
                }
            )
            btnInstalled.isEnabled = !busy && PatchKey.targetState(this@PatchActivity) == PatchKey.TargetState.ORIGINAL
            btnFile.isEnabled = !busy
            installStatus.text = PatchInstaller.status.value ?: ""
            if (demo && ++demoTicks > 3) return
            ui.postDelayed(this, 700)
        }
    }

    private fun run(collect: () -> Unit) {
        if (busy) return
        busy = true
        setBuilt(false)
        log.text = ""
        progress.visibility = View.VISIBLE
        exec.execute {
            val ok = runCatching {
                collect()
                patcher.build()
            }.onFailure { t ->
                runOnUiThread { log.append("✗ ${t.message ?: t.javaClass.simpleName}\n") }
                android.util.Log.e("BubblePatch", "patch failed", t)
            }.onSuccess {
                android.util.Log.i("BubblePatch", "BUILD OK ${patcher.output.path}")
            }.isSuccess
            runOnUiThread {
                busy = false
                progress.visibility = View.INVISIBLE
                setBuilt(ok)
            }
        }
    }

    private fun setBuilt(ok: Boolean) {
        btnInstall.isEnabled = ok
        btnSave.isEnabled = ok
    }

    private fun install() {
        if (!packageManager.canRequestPackageInstalls()) {
            toast(getString(R.string.patch_allow_unknown))
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val apk = patcher.output
        // A different signature can't be updated in place: the Play copy (or an older patch) goes first.
        val state = PatchKey.targetState(this)
        val sameKey = state == PatchKey.TargetState.PATCHED && PatchKey.installedWithPatchKey(this)
        if (state == PatchKey.TargetState.NOT_INSTALLED || sameKey) PatchInstaller.install(this, apk)
        else PatchInstaller.uninstallOriginal(this, apk)
    }

    private fun saveToDownloads() {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, patcher.output.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/BubbleMap")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return toast("Save failed")
        contentResolver.openOutputStream(uri)?.use { out -> patcher.output.inputStream().use { it.copyTo(out) } }
        toast(getString(R.string.patch_saved))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
