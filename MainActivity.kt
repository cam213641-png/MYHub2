package com.myhub.app
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*

class MainActivity : Activity() {
    private lateinit var wv: WebView
    private var cb: ValueCallback<Array<Uri>>? = null
    private val root: File = Environment.getExternalStorageDirectory()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            p += listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else p += Manifest.permission.READ_EXTERNAL_STORAGE
        requestPermissions(p.toTypedArray(), 1)
        wv = WebView(this)
        setContentView(wv)
        wv.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        wv.addJavascriptInterface(Bridge(), "Android")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                return if (r.url.host == "myhub.local") serve(r) else null
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(w: WebView, c: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                cb?.onReceiveValue(null); cb = c
                startActivityForResult(params.createIntent(), 7)
                return true
            }
        }
        wv.loadUrl("file:///android_asset/index.html")
    }

    override fun onActivityResult(rq: Int, rs: Int, d: Intent?) {
        if (rq == 7) { cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(rs, d)); cb = null }
        else super.onActivityResult(rq, rs, d)
    }

    @Deprecated("back keeps music playing")
    override fun onBackPressed() { moveTaskToBack(true) }

    private fun err(c: Int) = WebResourceResponse("text/plain", "utf-8", c, "Error", mapOf<String, String>(), ByteArrayInputStream(ByteArray(0)))

    private fun serve(r: WebResourceRequest): WebResourceResponse {
        val path = r.url.getQueryParameter("p") ?: return err(400)
        val f = File(path)
        try { if (!f.canonicalPath.startsWith(root.canonicalPath) || !f.isFile) return err(404) } catch (e: Exception) { return err(404) }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        val h = mutableMapOf("Access-Control-Allow-Origin" to "*", "Accept-Ranges" to "bytes")
        if (r.url.getQueryParameter("t") == "1" && mime.startsWith("image/")) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            val s = maxOf(1, maxOf(o.outWidth, o.outHeight) / 256)
            val bm = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return err(404)
            val bo = ByteArrayOutputStream()
            bm.compress(Bitmap.CompressFormat.JPEG, 70, bo)
            return WebResourceResponse("image/jpeg", null, 200, "OK", h, ByteArrayInputStream(bo.toByteArray()))
        }
        val len = f.length()
        val rg = r.requestHeaders["Range"]
        if (rg != null && rg.startsWith("bytes=")) {
            val p = rg.substring(6).split("-")
            val st = p[0].toLongOrNull() ?: 0L
            var en = p.getOrNull(1)?.toLongOrNull() ?: (len - 1)
            if (en >= len) en = len - 1
            if (st > en) return err(416)
            h["Content-Range"] = "bytes $st-$en/$len"
            h["Content-Length"] = (en - st + 1).toString()
            val ins = FileInputStream(f)
            ins.skip(st)
            return WebResourceResponse(mime, null, 206, "Partial Content", h, Limited(ins, en - st + 1))
        }
        h["Content-Length"] = len.toString()
        return WebResourceResponse(mime, null, 200, "OK", h, FileInputStream(f))
    }

    class Limited(i: InputStream, var left: Long) : FilterInputStream(i) {
        override fun read(): Int { if (left <= 0) return -1; val b = super.read(); if (b >= 0) left--; return b }
        override fun read(b: ByteArray, o: Int, l: Int): Int {
            if (left <= 0) return -1
            val n = super.read(b, o, minOf(l.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    inner class Bridge {
        @JavascriptInterface fun keepAlive(on: Boolean) {
            runOnUiThread {
                val i = Intent(this@MainActivity, PlaybackService::class.java)
                if (on) startForegroundService(i) else stopService(i)
            }
        }
        @JavascriptInterface fun rootPath(): String = root.path
        @JavascriptInterface fun hasAll(): Boolean =
            if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        @JavascriptInterface fun askAll() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 30) startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 2)
            }
        }
        @JavascriptInterface fun ls(path: String): String {
            val a = JSONArray()
            try {
                val d = File(if (path.isEmpty()) root.path else path)
                if (!d.canonicalPath.startsWith(root.canonicalPath)) return "[]"
                (d.listFiles() ?: emptyArray()).sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).forEach {
                    if (!it.name.startsWith(".")) a.put(JSONObject().put("n", it.name).put("p", it.path).put("d", it.isDirectory).put("s", it.length()).put("m", it.lastModified()))
                }
            } catch (e: Exception) {}
            return a.toString()
        }
        @JavascriptInterface fun media(kind: String, limit: Int): String {
            val uri = when (kind) {
                "i" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                "v" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            val cols = if (kind == "a") arrayOf("_data", "_display_name", "_size", "date_added", "title", "artist") else arrayOf("_data", "_display_name", "_size", "date_added")
            val a = JSONArray()
            try {
                contentResolver.query(uri, cols, null, null, "date_added DESC")?.use { c ->
                    var k = 0
                    while (c.moveToNext() && k < limit) {
                        val o = JSONObject().put("p", c.getString(0)).put("n", c.getString(1)).put("s", c.getLong(2)).put("d", c.getLong(3))
                        if (kind == "a") { o.put("t", c.getString(4)); o.put("a", c.getString(5)) }
                        a.put(o); k++
                    }
                }
            } catch (e: Exception) {}
            return a.toString()
        }
    }
}
