package com.mustafagumus.colorby

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub Releases of privatemustafa/BANYO and installs a newer build. */
object Updater {
    private const val API = "https://api.github.com/repos/privatemustafa/BANYO/releases/latest"

    data class Info(val code: Long, val name: String, val url: String)

    fun currentCode(ctx: Context): Long = try {
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
    } catch (e: Exception) { 0L }

    fun check(ctx: Context): Info? = try {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        if (conn.responseCode != 200) null else {
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = j.optString("tag_name")
            val code = tag.removePrefix("v").toLongOrNull() ?: 0L
            val assets = j.optJSONArray("assets")
            var url: String? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
            if (url != null && code > currentCode(ctx)) Info(code, tag, url) else null
        }
    } catch (e: Exception) { null }

    fun download(ctx: Context, info: Info, onProgress: (Int) -> Unit): File? = try {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "ColorbyMUSTAFAGUMUS-${info.name}.apk")
        val conn = URL(info.url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        val total = conn.contentLengthLong
        conn.inputStream.use { inp ->
            out.outputStream().use { os ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        out
    } catch (e: Exception) { null }

    fun install(ctx: Context, apk: File) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(ctx, "\"Uygulama yükleme\" iznini ver, sonra tekrar Güncelle'ye bas", Toast.LENGTH_LONG).show()
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
            return
        }
        val uri = FileProvider.getUriForFile(ctx, "com.mustafagumus.colorby.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
