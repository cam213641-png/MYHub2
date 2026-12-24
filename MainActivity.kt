package com.myhub.app
import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.view.View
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
        p += listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        requestPermissions(p.toTypedArray(), 1)
        wv = WebView(this)
        setContentView(wv)
        wv.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false; textZoom = 100
        }
        wv.addJavascriptInterface(Bridge(), "Android")
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        wv.setBackgroundColor(Color.parseColor("#07080d"))
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = !(r.url.scheme == "file" || r.url.host == "myhub.local")
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                return if (r.url.host == "myhub.local") serve(r) else null
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) {
                runOnUiThread {
                    val need = mutableListOf<String>()
                    for (x in r.resources) {
                        if (x == PermissionRequest.RESOURCE_VIDEO_CAPTURE && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.CAMERA
                        if (x == PermissionRequest.RESOURCE_AUDIO_CAPTURE && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
                    }
                    if (need.isEmpty()) r.grant(r.resources) else { requestPermissions(need.toTypedArray(), 3); r.deny() }
                }
            }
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
        if (r.url.path == "/c") {
            val mr = MediaMetadataRetriever()
            try {
                mr.setDataSource(path)
                val b = mr.embeddedPicture ?: return err(404)
                val png = b.size > 3 && b[1] == 'P'.code.toByte()
                return WebResourceResponse(if (png) "image/png" else "image/jpeg", null, 200, "OK", h, ByteArrayInputStream(b))
            } catch (e: Exception) { return err(404) } finally { try { mr.release() } catch (e: Exception) {} }
        }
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
        private val outs = HashMap<String, OutputStream>()
        private val uris = HashMap<String, Uri>()
        @JavascriptInterface fun beginSave(name: String, mime: String): String = beginSaveTo(name, mime, "MyHub")
        @JavascriptInterface fun beginSaveTo(name: String, mime: String, sub: String): String {
            return try {
                val img = mime.startsWith("image"); val vid = mime.startsWith("video")
                val coll = if (img) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else if (vid) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else if (mime.startsWith("audio") || Build.VERSION.SDK_INT < 29) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val cv = ContentValues()
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, if (img) "Pictures/$sub" else if (vid) "Movies/$sub" else if (mime.startsWith("audio")) "Music/$sub" else "Download/$sub")
                    cv.put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val u = contentResolver.insert(coll, cv) ?: return ""
                val o = contentResolver.openOutputStream(u) ?: return ""
                val id = u.toString(); outs[id] = o; uris[id] = u; id
            } catch (e: Exception) { "" }
        }
        @JavascriptInterface fun saveChunk(id: String, b64: String): Boolean = try { outs[id]!!.write(Base64.decode(b64, Base64.DEFAULT)); true } catch (e: Exception) { false }
        @JavascriptInterface fun endSave(id: String): String = try {
            outs.remove(id)?.close()
            val u = uris.remove(id)
            if (u != null && Build.VERSION.SDK_INT >= 29) { val cv = ContentValues(); cv.put(MediaStore.MediaColumns.IS_PENDING, 0); contentResolver.update(u, cv, null, null) }
            "ok"
        } catch (e: Exception) { "" }
        @JavascriptInterface fun mkdir(path: String): Boolean = try { val d = File(path); d.canonicalPath.startsWith(root.canonicalPath) && (d.exists() || d.mkdirs()) } catch (e: Exception) { false }
        @JavascriptInterface fun beginFile(path: String): String = try {
            val f = File(path)
            if (!f.canonicalPath.startsWith(root.canonicalPath)) "" else { f.parentFile?.mkdirs(); outs[path] = FileOutputStream(f); path }
        } catch (e: Exception) { "" }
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
