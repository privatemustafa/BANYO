package com.mustafagumus.colorby

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pageReady = false
    private var pendingCount = -1
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val sharedDir by lazy { File(cacheDir, "shared").apply { mkdirs() } }

    // our own picker: every image is decoded natively (HEIC, DNG, orientation) and handed to the page
    private val imagePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importUris(uris)
    }
    // plain <input type=file> inside the page (reference photo, .cube LUT)
    private val pickForPage = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        fileCallback?.onReceiveValue(uris.toTypedArray()); fileCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        setContentView(web)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/shared/") { path ->
                val f = File(sharedDir, path.substringBefore('?'))
                if (f.exists()) WebResourceResponse("image/jpeg", null, FileInputStream(f)) else null
            }
            .build()

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
        }
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                if (pendingCount >= 0) { deliver(pendingCount); pendingCount = -1 }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                val types = params.acceptTypes.filter { it.contains("/") }.ifEmpty { listOf("*/*") }
                return try { pickForPage.launch(types.toTypedArray()); true } catch (e: Exception) { fileCallback = null; false }
            }
        }
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.cbmBack?cbmBack():false") { r -> if (r != "true") finish() }
            }
        })
        handleIntent(intent)
        checkUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_SEND -> stream(i)?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> streams(i)?.let { uris.addAll(it) }
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> i.data?.let { uris.add(it) }
        }
        if (uris.isNotEmpty()) importUris(uris)
    }

    @Suppress("DEPRECATION")
    private fun stream(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri>? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)

    /** Decode each photo natively (keeps orientation, reads HEIC and DNG), cap at 4000 px, hand it to the page. */
    private fun importUris(uris: List<Uri>) {
        toast("${uris.size} foto açılıyor…")
        io.execute {
            sharedDir.listFiles()?.forEach { it.delete() }
            var n = 0
            for (u in uris.take(40)) {
                try {
                    val src = ImageDecoder.createSource(contentResolver, u)
                    val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width; val h = info.size.height; val m = maxOf(w, h)
                        if (m > 4000) { val s = 4000f / m; dec.setTargetSize((w * s).toInt(), (h * s).toInt()) }
                    }
                    File(sharedDir, "$n.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    bmp.recycle()
                    n++
                } catch (e: Exception) {
                    main.post { toast("Bir foto açılamadı") }
                }
            }
            main.post { if (pageReady) deliver(n) else pendingCount = n }
        }
    }

    private fun deliver(n: Int) {
        if (n > 0) web.evaluateJavascript("window.cbmFiles&&cbmFiles($n)", null)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    inner class Bridge {
        @JavascriptInterface
        fun pickImages() { main.post { imagePicker.launch(arrayOf("image/*")) } }

        @JavascriptInterface
        fun saveImage(b64: String, name: String): String = save(b64, name, "image/jpeg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/ColorbyMUSTAFAGUMUS")

        @JavascriptInterface
        fun saveVideo(b64: String, mime: String): String {
            val clean = mime.substringBefore(';')
            val ext = if (clean.contains("mp4")) "mp4" else "webm"
            return save(b64, "CBM_gelisme_${System.currentTimeMillis()}.$ext", clean, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/ColorbyMUSTAFAGUMUS")
        }

        @JavascriptInterface
        fun version(): String = "v" + Updater.currentCode(this@MainActivity)
    }

    private fun save(b64: String, name: String, mime: String, collection: Uri, dir: String): String = try {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, v)!!
        contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0)
        contentResolver.update(uri, v, null, null)
        uri.toString()
    } catch (e: Exception) { "" }

    @Suppress("DEPRECATION")
    private fun checkUpdate() {
        io.execute {
            val info = Updater.check(this) ?: return@execute
            main.post {
                AlertDialog.Builder(this)
                    .setTitle("Yeni sürüm: ${info.name}")
                    .setMessage("ColorbyMUSTAFAGUMUS güncellensin mi?")
                    .setPositiveButton("Güncelle") { _, _ ->
                        val pd = ProgressDialog(this).apply { setMessage("İndiriliyor…"); setProgressStyle(ProgressDialog.STYLE_HORIZONTAL); max = 100; setCancelable(false); show() }
                        io.execute {
                            val apk = Updater.download(this, info) { p -> main.post { pd.progress = p } }
                            main.post { pd.dismiss(); if (apk != null) Updater.install(this, apk) else toast("İndirilemedi") }
                        }
                    }
                    .setNegativeButton("Sonra", null)
                    .show()
            }
        }
    }
}
