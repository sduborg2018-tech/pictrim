package com.pictrim.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors

/** Shows the app in assets/index.html and gives it what a page cannot do: saving, sharing, HEIC. */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var files: Files
    private val work = Executors.newSingleThreadExecutor()

    private var picking: ValueCallback<Array<Uri>>? = null
    private var waitingToSave: String? = null
    private var received = JSONArray()
    private var ready = false

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uris = ArrayList<Uri>()
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
            } else {
                data.data?.let { uris.add(it) }
            }
        }
        picking?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        picking = null
    }

    private val askToSave = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val id = waitingToSave
        waitingToSave = null
        if (id != null) { if (granted) saveNow(id) else done(id, false, "permission") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        files = Files(this)
        files.clear()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        val background = Color.rgb(0xF5, 0xF7, 0xFB)
        web = WebView(this)
        web.setBackgroundColor(background)
        val root = FrameLayout(this)
        root.setBackgroundColor(background)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        // Keeps the app clear of the status bar, the camera hole and the keyboard
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val space = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(space.left, space.top, space.right, space.bottom)
            WindowInsetsCompat.CONSUMED
        }

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = true
        web.addJavascriptInterface(Bridge(), "PicTrimAndroid")

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/made/") { path -> serve(files.made(path), "image/jpeg") }
            .addPathHandler("/shared/") { path -> serve(files.shared(path), "application/octet-stream") }
            .build()

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            // Nothing but the app itself ever opens here
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.host != WebViewAssetLoader.DEFAULT_DOMAIN

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
            }

            // Very large photos can use up the memory. Start again in place of closing.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                root.removeView(view)
                view.destroy()
                recreate()
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                picking?.onReceiveValue(null)
                picking = callback
                val intent = Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                return try {
                    pick.launch(intent)
                    true
                } catch (e: android.content.ActivityNotFoundException) {
                    picking = null
                    callback.onReceiveValue(null)
                    true
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.pictrimBack ? pictrimBack() : false") { handled ->
                    if (handled != "true") moveTaskToBack(true)
                }
            }
        })

        web.loadUrl("https://" + WebViewAssetLoader.DEFAULT_DOMAIN + "/assets/index.html")
        if (savedInstanceState == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }

    private fun serve(file: File, type: String): WebResourceResponse? =
        if (file.isFile) WebResourceResponse(type, null, FileInputStream(file)) else null

    /** Photos sent to PicTrim with another app's Share button. */
    private fun receive(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        work.execute {
            val list = JSONArray()
            var missed = 0
            for (uri in uris.take(15)) {
                try {
                    val key = files.receive(contentResolver.openInputStream(uri) ?: continue)
                    list.put(
                        JSONObject()
                            .put("name", nameOf(uri))
                            .put("type", files.typeOf(key) ?: contentResolver.getType(uri) ?: "")
                            .put("path", "/shared/$key")
                    )
                } catch (e: Exception) {
                    // This one photo cannot be read. The others still open.
                    Log.w("PicTrim", "A shared photo cannot be read", e)
                    missed++
                }
            }
            if (missed > 0) list.put(JSONObject().put("missed", missed))
            runOnUiThread {
                synchronized(this) { received = list }
                if (ready) web.evaluateJavascript("window.started && pictrimShared()", null)
            }
        }
    }

    private fun nameOf(uri: Uri): String {
        val name = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return name ?: "photo.jpg"
    }

    /** Tells the page how something it asked for ended. */
    private fun done(id: String, ok: Boolean, text: String) = runOnUiThread {
        web.evaluateJavascript("pictrimDone(${JSONObject.quote(id)}, $ok, ${JSONObject.quote(text)})", null)
    }

    private fun saveNow(id: String) = work.execute {
        try {
            files.save(id)
            done(id, true, "")
        } catch (e: Exception) {
            done(id, false, "failed")
        }
    }

    /** What the page can call. These run on a thread of their own, not on the main one. */
    private inner class Bridge {
        @JavascriptInterface
        fun begin(name: String, type: String): String = files.begin(name, type)

        @JavascriptInterface
        fun chunk(id: String, base64: String) = files.add(id, base64)

        @JavascriptInterface
        fun save(id: String) = runOnUiThread {
            // Android 9 and older ask once before an app may add to the gallery
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (Build.VERSION.SDK_INT >= 29 ||
                ContextCompat.checkSelfPermission(this@MainActivity, permission) == PackageManager.PERMISSION_GRANTED
            ) {
                saveNow(id)
            } else {
                waitingToSave = id
                askToSave.launch(permission)
            }
        }

        @JavascriptInterface
        fun share(ids: String) = runOnUiThread { startActivity(files.shareIntent(ids.split(','))) }

        @JavascriptInterface
        fun decode(id: String) {
            if (Build.VERSION.SDK_INT < 28) {
                done(id, false, "old")
                return
            }
            work.execute {
                try {
                    files.heicToJpeg(id)
                    done(id, true, "")
                } catch (e: Exception) {
                    done(id, false, "failed")
                }
            }
        }

        @JavascriptInterface
        fun shared(): String = synchronized(this@MainActivity) {
            val list = received.toString()
            received = JSONArray()
            list
        }
    }
}
