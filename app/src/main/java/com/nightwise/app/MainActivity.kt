package com.nightwise.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import android.os.Build
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pageReady = false
    private var pendingImport: String? = null
    /** Tab to open once the page is ready (e.g. the widget opens Alarms when none is set). */
    private var pendingTab: String? = null
    private var pendingName: String = ""

    private var afterHealthPerms: ((Set<String>) -> Unit)? = null
    private val healthPerms = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        afterHealthPerms?.invoke(granted)
        afterHealthPerms = null
    }

    private var pickingFor: String = ""

    /** Microphone permission for "Listen while I sleep"; the answer goes back to the page. */
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        sendJs("nwMicResult", micState(granted))
    }

    fun micState(granted: Boolean? = null): String {
        val ok = granted ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        return when {
            ok -> "granted"
            ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO) -> "ask"
            granted == false -> "denied"
            else -> "ask"
        }
    }

    fun requestMic() = runOnUiThread { micPerm.launch(Manifest.permission.RECORD_AUDIO) }
    private val pickTone = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data ?: return@registerForActivityResult
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        val title = if (uri == null) "Default alarm sound" else try {
            RingtoneManager.getRingtone(this, uri)?.getTitle(this) ?: "Custom sound"
        } catch (_: Exception) { "Custom sound" }
        sendJs("nwSoundPicked", JSONObject().put("uri", uri?.toString() ?: "").put("title", title).toString())
    }

    fun pickSound(current: String) {
        runOnUiThread {
            val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_RINGTONE)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alarm sound")
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            if (current.isNotEmpty()) i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(current))
            pickingFor = current
            try { pickTone.launch(i) } catch (_: Exception) { }
        }
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        fileCallback = null
    }

    private var pendingSave: String? = null
    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val text = pendingSave
        pendingSave = null
        if (uri == null || text == null) { sendJs("nwSaved", JSONObject().put("ok", false).put("cancelled", true).toString()); return@registerForActivityResult }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = try {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
            } catch (_: Exception) { false }
            sendJs("nwSaved", JSONObject().put("ok", ok).put("name", fileName(uri)).toString())
        }
    }

    /** Lets the person choose where to save an export file (Downloads, Google Drive, ...), then writes [text] there. */
    fun saveFile(name: String, text: String) = runOnUiThread {
        pendingSave = text
        try { createDoc.launch(name) } catch (_: Exception) {
            pendingSave = null
            sendJs("nwSaved", JSONObject().put("ok", false).toString())
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.clipsRoot(this).mkdirs()
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            // Sleep-sound clips, played inside the app only (never uploaded).
            .addPathHandler("/clips/", WebViewAssetLoader.InternalStoragePathHandler(this, Store.clipsRoot(this)))
            .build()

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#0B1418"))
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0B1418"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        // Respect the phone's font size setting.
        web.settings.textZoom = (resources.configuration.fontScale * 100).toInt().coerceIn(85, 200)
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                deliverImport()
                deliverTab()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == "appassets.androidplatform.net") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: Exception) { }
                return true
            }
        }
        // Lets the page's "Choose Sleep Cycle file" button open the Android file picker.
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: WebChromeClient.FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    pickFile.launch("*/*")
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    false
                }
            }
        }
        web.addJavascriptInterface(Bridge(this), "Android")
        web.addJavascriptInterface(SeedlingNative(this), "SeedlingNative")
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Android 15 draws apps edge to edge: keep content clear of the status and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }

        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        handleTab(intent)
        handleShare(intent)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.nwBack?window.nwBack():false") { r ->
                    if (r != "true") finish()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTab(intent)
        handleShare(intent)
    }

    /** A Sleep Cycle CSV shared to Nightwise ("Share" → Nightwise) is read and handed to the importer. */
    private fun handleShare(incoming: Intent?) {
        val intent = incoming ?: return
        if (intent.action != Intent.ACTION_SEND) return
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        // Raw bytes go to the page, which reads CSV, Excel (.xlsx), zip and JSON exports.
        val bytes: ByteArray? = try {
            if (uri != null) {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } else {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.toByteArray(Charsets.UTF_8)
            }
        } catch (_: Exception) { null }
        intent.action = Intent.ACTION_MAIN
        if (bytes == null || bytes.isEmpty() || bytes.size > 40_000_000) return
        pendingName = if (uri != null) fileName(uri) else "shared.txt"
        pendingImport = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        deliverImport()
    }

    private fun fileName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) ?: "" else ""
        } ?: ""
    } catch (_: Exception) { "" }

    /** Sleep Cycle exports may be UTF-8 or UTF-16; detect which. */
    private fun decode(b: ByteArray): String {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, Charsets.UTF_16LE).removePrefix("\uFEFF")
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, Charsets.UTF_16BE).removePrefix("\uFEFF")
        var zEven = 0
        var zOdd = 0
        for (i in 0 until minOf(b.size, 400)) if (b[i].toInt() == 0) { if (i % 2 == 0) zEven++ else zOdd++ }
        return when {
            zOdd > 50 -> String(b, Charsets.UTF_16LE)
            zEven > 50 -> String(b, Charsets.UTF_16BE)
            else -> String(b, Charsets.UTF_8)
        }
    }

    private fun handleTab(i: Intent?) {
        // Quick Settings tile: start tracking with tonight's settings, no questions.
        if (i?.getBooleanExtra("track", false) == true) {
            i.removeExtra("track")
            pendingTab = "track"
            deliverTab()
            return
        }
        val t = i?.getStringExtra("tab") ?: return
        if (t !in setOf("tonight", "log", "rhythm", "alarms", "journal")) return
        val quick = i.getBooleanExtra("quick", false)
        i.removeExtra("tab")
        i.removeExtra("quick")
        pendingTab = if (quick) "quick" else t
        deliverTab()
    }

    private fun deliverTab() {
        val t = pendingTab ?: return
        if (!pageReady) return
        pendingTab = null
        web.evaluateJavascript(
            if (t == "track") "window.nwTrackNow&&window.nwTrackNow()"
            else if (t == "quick") "window.nwQuick&&window.nwQuick()" else "window.nwShow&&window.nwShow(" + JSONObject.quote(t) + ")", null
        )
    }

    private fun deliverImport() {
        val t = pendingImport ?: return
        if (!pageReady) return
        pendingImport = null
        web.evaluateJavascript("window.nwImportB64&&window.nwImportB64(" + JSONObject.quote(t) + "," + JSONObject.quote(pendingName) + ")", null)
    }

    private fun sendJs(fn: String, json: String) {
        runOnUiThread {
            web.evaluateJavascript("window.$fn&&window.$fn(" + JSONObject.quote(json) + ")", null)
        }
    }

    /** Ask for Health Connect access if needed, then run [then] with the granted permissions. */
    private fun withHealth(then: (Set<String>) -> Unit, denied: () -> Unit) {
        runOnUiThread {
            if (!Health.available(this)) { denied(); return@runOnUiThread }
            val client = Health.client(this)
            lifecycleScope.launch {
                try {
                    val wanted = Health.wanted(client)
                    val granted = client.permissionController.getGrantedPermissions()
                    if (granted.containsAll(wanted)) {
                        then(granted)
                    } else {
                        afterHealthPerms = { g -> if (g.contains(Health.READ) || g.contains(Health.WRITE)) then(g) else denied() }
                        healthPerms.launch(wanted)
                    }
                } catch (_: Exception) { denied() }
            }
        }
    }

    fun healthImport() {
        withHealth({ granted ->
            if (!granted.contains(Health.READ)) {
                sendJs("nwHealthResult", Health.error("Nightwise wasn't allowed to read sleep in Health Connect."))
            } else {
                lifecycleScope.launch {
                    val result = try {
                        Health.readAll(Health.client(this@MainActivity), granted)
                    } catch (e: Exception) {
                        Health.error("Couldn't read from Health Connect: " + (e.message ?: "unknown error"))
                    }
                    sendJs("nwHealthResult", result)
                }
            }
        }, {
            sendJs("nwHealthResult", Health.error("Health Connect isn't available or access wasn't given. You can install or update it from the Play Store."))
        })
    }

    fun healthRequest() {
        withHealth({ g -> sendJs("nwHealthPerm", JSONObject().put("write", g.contains(Health.WRITE)).toString()) },
            { sendJs("nwHealthPerm", JSONObject().put("write", false).toString()) })
    }

    fun jsUpdate() { if (::web.isInitialized) web.evaluateJavascript("window.nwUpdate&&window.nwUpdate()", null) }

    fun keepScreenOn(on: Boolean) {
        runOnUiThread {
            if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val lp = window.attributes
            lp.screenBrightness = if (on) 0.02f else android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
    }

    /** Prints the page (the report overlay; print CSS hides the rest) or saves it as a PDF via Android's print screen. */
    fun printPage(title: String) {
        runOnUiThread {
            try {
                val name = title.take(60).ifBlank { "Nightwise" }
                getSystemService(PrintManager::class.java).print(name, web.createPrintDocumentAdapter(name), PrintAttributes.Builder().build())
            } catch (_: Exception) { }
        }
    }

    /** Quiet sync on opening the app: only if reading was already allowed (never shows a permission screen). */
    fun healthSync(days: Int) {
        runOnUiThread {
            if (!Health.available(this)) return@runOnUiThread
            lifecycleScope.launch {
                try {
                    val client = Health.client(this@MainActivity)
                    val granted = client.permissionController.getGrantedPermissions()
                    try { Health.reconcile(client, packageName) } catch (_: Exception) { }
                    if (granted.contains(Health.READ)) sendJs("nwHealthSync", Health.readAll(client, granted, days.coerceIn(1, 60).toLong()))
                } catch (_: Exception) { }
            }
        }
    }

    /** Overnight heart and breathing data for the given nights, read quietly (never shows a permission screen); replies through nwVitals. */
    fun healthVitals(windows: String) {
        runOnUiThread {
            if (!Health.available(this)) return@runOnUiThread
            lifecycleScope.launch {
                val result = try {
                    val client = Health.client(this@MainActivity)
                    val granted = client.permissionController.getGrantedPermissions()
                    if (Health.VITALS.none { granted.contains(it) }) JSONObject().put("ok", true).put("granted", false).toString()
                    else Health.readVitals(client, granted, windows)
                } catch (e: Exception) {
                    Health.error(e.message ?: "unknown error")
                }
                sendJs("nwVitals", result)
            }
        }
    }

    /** Asks Health Connect for heart and breathing data; replies through nwVitalsPerm. */
    fun healthAskVitals() {
        runOnUiThread {
            val no = JSONObject().put("granted", false).toString()
            if (!Health.available(this)) { sendJs("nwVitalsPerm", no); return@runOnUiThread }
            afterHealthPerms = { g -> sendJs("nwVitalsPerm", JSONObject().put("granted", Health.VITALS.any { g.contains(it) }).toString()) }
            try { healthPerms.launch(Health.VITALS + Health.READ) } catch (_: Exception) { afterHealthPerms = null; sendJs("nwVitalsPerm", no) }
        }
    }

    fun healthWrite(start: Long, end: Long, id: String, stages: String = "[]") {
        runOnUiThread {
            if (!Health.available(this)) return@runOnUiThread
            lifecycleScope.launch {
                try {
                    val client = Health.client(this@MainActivity)
                    if (client.permissionController.getGrantedPermissions().contains(Health.WRITE)) {
                        Health.write(client, packageName, start, end, id, stages)
                    }
                } catch (_: Exception) { }
            }
        }
    }

    private var reconciledAt = 0L

    /**
     * The watch's night often reaches Health Connect after Nightwise saved its own, which made Samsung Health
     * show two nights. Each time the app opens (at most every 20 min), drop Nightwise's copy of any night the
     * watch now covers. Silent: it never asks for permission.
     */
    private fun reconcileHealth() {
        val now = System.currentTimeMillis()
        if (now - reconciledAt < 20 * 60_000L) return
        reconciledAt = now
        if (!Health.available(this)) return
        lifecycleScope.launch {
            try { Health.reconcile(Health.client(this@MainActivity), packageName) } catch (_: Exception) { }
        }
    }

    override fun onResume() {
        super.onResume()
        reconcileHealth()
        TrackingService.ensure(this, true) // restart tracking, or listening, if Android stopped it overnight
        if (::web.isInitialized) web.evaluateJavascript("window.nwResume&&window.nwResume()", null)
        Updates.check(this, false) { runOnUiThread { if (::web.isInitialized) web.evaluateJavascript("window.nwUpdate&&window.nwUpdate()", null) } }
    }
}
