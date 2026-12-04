package com.mustafagumus.colorby

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.ProgressDialog
import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.PackageManager
import android.util.Size
import android.view.HapticFeedbackConstants
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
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
    private val imagePicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(40)) { uris ->
        if (uris.isNotEmpty()) importUris(uris)
    }
    private val permAsk = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        web.evaluateJavascript("window.cbmGalleryReady&&cbmGalleryReady('${galleryPermission()}')", null)
    }
    private val thumbDir by lazy { File(cacheDir, "thumbs").apply { mkdirs() } }
    private val photoDir by lazy { File(cacheDir, "photos").apply { mkdirs() } }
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
            .addPathHandler("/thumb/") { path -> serveThumb(path) }
            .addPathHandler("/photo/") { path -> servePhoto(path) }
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
        fun exitApp() { main.post { finish() } }

        @JavascriptInterface
        fun pickImages() { main.post { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }

        @JavascriptInterface
        fun galleryPermission(): String = this@MainActivity.galleryPermission()

        @JavascriptInterface
        fun requestGallery() {
            main.post {
                val perms = when {
                    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
                    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                permAsk.launch(perms)
            }
        }

        /** One page of the phone's photos, newest first. filter = "all" or "edited" (our own exports). */
        @JavascriptInterface
        fun galleryPage(offset: Int, limit: Int, filter: String): String {
            val out = JSONArray()
            try {
                val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT)
                val sel = if (filter == "edited") "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" else null
                val args = if (filter == "edited") arrayOf("Pictures/tonea%", "Pictures/ColorbyMUSTAFAGUMUS%") else null
                contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                    if (c.moveToPosition(offset)) {
                        var n = 0
                        do {
                            val taken = c.getLong(1)
                            out.put(JSONObject().put("id", c.getLong(0)).put("date", if (taken > 0) taken else c.getLong(2) * 1000).put("w", c.getInt(3)).put("h", c.getInt(4)))
                            n++
                        } while (n < limit && c.moveToNext())
                    }
                }
            } catch (e: Exception) { }
            return out.toString()
        }

        @JavascriptInterface
        fun haptic(kind: String) {
            main.post {
                val k = when {
                    kind == "tick" -> HapticFeedbackConstants.CLOCK_TICK
                    Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
                    else -> HapticFeedbackConstants.LONG_PRESS
                }
                web.performHapticFeedback(k)
            }
        }

        @JavascriptInterface
        fun saveImage(b64: String, name: String): String = save(b64, name, "image/jpeg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/tonea")

        @JavascriptInterface
        fun saveVideo(b64: String, mime: String): String {
            val clean = mime.substringBefore(';')
            val ext = if (clean.contains("mp4")) "mp4" else "webm"
            return save(b64, "CBM_gelisme_${System.currentTimeMillis()}.$ext", clean, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/tonea")
        }

        @JavascriptInterface
        fun version(): String = "v" + Updater.currentCode(this@MainActivity)
    }

    fun galleryPermission(): String {
        fun ok(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 33 && ok(Manifest.permission.READ_MEDIA_IMAGES) -> "full"
            Build.VERSION.SDK_INT >= 34 && ok(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> "partial"
            Build.VERSION.SDK_INT < 33 && ok(Manifest.permission.READ_EXTERNAL_STORAGE) -> "full"
            else -> "none"
        }
    }

    private fun idOf(path: String): Long? = path.substringBefore('?').substringBefore('.').toLongOrNull()

    /** Small contact-sheet frame for the home screen, cached on disk. */
    private fun serveThumb(path: String): WebResourceResponse? {
        val id = idOf(path) ?: return null
        val f = File(thumbDir, "$id.jpg")
        if (!f.exists()) try {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            val bmp = contentResolver.loadThumbnail(uri, Size(420, 420), null)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
        } catch (e: Exception) { return null }
        return WebResourceResponse("image/jpeg", null, FileInputStream(f))
    }

    /** Full photo for the editor: decoded natively (orientation, HEIC, DNG), max 4000 px. */
    private fun servePhoto(path: String): WebResourceResponse? {
        val id = idOf(path) ?: return null
        val f = File(photoDir, "$id.jpg")
        if (!f.exists()) try {
            photoDir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(24)?.forEach { it.delete() }
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { dec, info, _ ->
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width; val h = info.size.height; val m = maxOf(w, h)
                if (m > 4000) { val s = 4000f / m; dec.setTargetSize((w * s).toInt(), (h * s).toInt()) }
            }
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bmp.recycle()
        } catch (e: Exception) { return null }
        return WebResourceResponse("image/jpeg", null, FileInputStream(f))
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
                    .setMessage("tonea güncellensin mi?")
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
