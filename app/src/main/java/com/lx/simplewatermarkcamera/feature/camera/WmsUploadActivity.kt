package com.lx.simplewatermarkcamera.feature.camera

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class WmsUploadActivity : ComponentActivity() {
    private data class Photo(val uri: Uri, val name: String, val size: Long)
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var choose: Button
    private lateinit var send: Button
    private var page = ""
    private var csrf = ""
    private var cookie = ""
    private var photos = listOf<Photo>()
    private var completed = 0
    private var busy = false
    private var maxFiles = 20
    private var uploadedBefore = 0
    private var replaceSingle = false
    private var maxBytes = 20L * 1024 * 1024
    private fun remaining(): Int = if (replaceSingle) 1 else (maxFiles - uploadedBefore - completed).coerceAtLeast(0)
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uris = result.data?.getStringArrayListExtra("photo_uris")?.map(Uri::parse).orEmpty()
        runCatching {
            require(uris.size <= remaining()) {
                if (replaceSingle) "该二维码只能上传 1 张，请只选 1 张" else "该二维码最多还能上传 ${remaining()} 张，请重新选择"
            }
            photos = uris.map { uri ->
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    require(it.moveToFirst()) { "无法读取照片" }
                    Photo(uri, it.getString(0), if (it.isNull(1)) -1 else it.getLong(1))
                } ?: error("无法读取照片")
            }
            require(photos.all { it.size in 1..maxBytes }) { "请选择单张不超过 ${size(maxBytes)} 的照片" }
            status.text = "已选择 ${photos.size} 张，共 ${size(photos.sumOf { it.size })}，开始上传…"
            upload()
        }.onFailure { photos = emptyList(); send.visibility = android.view.View.GONE; status.text = it.message }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getStringExtra("upload_url").orEmpty()
        val uri = Uri.parse(page)
        if (uri.scheme != "https" || uri.host != "wms.bitfix.cc" ||
            !Regex("^/mobile-upload/[A-Za-z0-9]+$").matches(uri.path.orEmpty())) { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 32, 24, 24) }
        root.addView(TextView(this).apply { text = "上传照片到 WMS"; textSize = 24f })
        root.addView(TextView(this).apply { text = "上传完成后，请在电脑端提交业务表单以正式保存附件。" })
        status = TextView(this).apply { text = "正在连接上传会话…"; textSize = 18f; setPadding(0, 32, 0, 32) }
        root.addView(status)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        root.addView(progress, LinearLayout.LayoutParams(-1, -2))
        choose = Button(this).apply { text = "选择照片"; isEnabled = false; setOnClickListener { openPicker() } }
        send = Button(this).apply { text = "重试剩余照片"; visibility = android.view.View.GONE; setOnClickListener { upload() } }
        root.addView(choose); root.addView(send)
        root.addView(Button(this).apply { text = "返回"; setOnClickListener { if (!busy) finish() else Toast.makeText(context, "正在上传，请等待完成", Toast.LENGTH_SHORT).show() } })
        setContentView(root)
        loadSession()
    }

    private fun connection(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = false
        if (cookie.isNotEmpty()) setRequestProperty("Cookie", cookie)
    }

    private fun loadSession() {
        worker.execute {
            runCatching {
                val conn = connection(page)
                try {
                    require(conn.responseCode == 200) { "二维码已失效或无法连接，请重新扫码" }
                    cookie = conn.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten()
                        .joinToString("; ") { it.substringBefore(';') }
                    val html = conn.inputStream.bufferedReader().use { it.readText() }
                    csrf = Regex("<meta\\s+name=[\"']csrf-token[\"']\\s+content=[\"']([^\"']+)").find(html)?.groupValues?.get(1)
                        ?: error("无法读取上传凭证，请重新扫码")
                    readLimits(html)
                } finally { conn.disconnect() }
                runOnUiThread {
                    status.text = when {
                        replaceSingle -> "连接成功。该二维码为运单图片，只能上传 1 张（再次上传会替换上一张），选好后自动上传"
                        remaining() <= 0 -> "该二维码已达到 $maxFiles 张上限，请在电脑端获取新二维码"
                        else -> "连接成功，最多还能上传 ${remaining()} 张，单张不超过 ${size(maxBytes)}，选好后自动上传"
                    }
                    choose.isEnabled = remaining() > 0
                    if (remaining() > 0) openPicker()
                }
            }.onFailure { runOnUiThread { status.text = it.message } }
        }
    }

    private fun openPicker() {
        if (busy || isFinishing || remaining() <= 0) return
        picker.launch(
            android.content.Intent(this, com.lx.simplewatermarkcamera.feature.preview.PhotoGalleryActivity::class.java)
                .putExtra("pick_for_upload", true)
                .putExtra("pick_max", remaining())
        )
    }

    private fun readLimits(html: String) {
        fun intOf(pattern: String) = Regex(pattern).find(html)?.groupValues?.get(1)?.toIntOrNull()
        intOf("const\\s+maxFiles\\s*=\\s*(\\d+)")?.takeIf { it > 0 }?.let { maxFiles = it }
        intOf("let\\s+uploadedCount\\s*=\\s*(\\d+)")?.let { uploadedBefore = it }
        replaceSingle = Regex("const\\s+replaceSingle\\s*=\\s*true").containsMatchIn(html)
        Regex("(?:单个不超过|file\\(s\\),)\\s*([0-9]+(?:\\.[0-9]+)?)\\s*MB").find(html)?.groupValues?.get(1)
            ?.toDoubleOrNull()?.takeIf { it > 0 }?.let { maxBytes = (it * 1024 * 1024).toLong() }
    }

    private fun upload() {
        if (busy || photos.isEmpty()) return
        busy = true; choose.isEnabled = false; send.visibility = android.view.View.GONE
        val batch = photos.toList()
        worker.execute {
            val total = batch.sumOf { it.size }.coerceAtLeast(1)
            val started = System.nanoTime()
            runCatching {
                uploadBatch(batch) { bytes ->
                    val seconds = (System.nanoTime() - started) / 1e9
                    runOnUiThread {
                        progress.progress = (bytes * 1000 / total).toInt()
                        status.text = "${batch.size} 张一起上传 · ${bytes * 100 / total}%\n${size(bytes)} / ${size(total)}\n${size((bytes / seconds.coerceAtLeast(0.1)).toLong())}/秒\n传输完成后等待 WMS 确认"
                    }
                }
                completed += batch.size
                photos = emptyList()
                runOnUiThread {
                    progress.progress = 1000
                    status.text = "${batch.size} 张照片上传成功，正在返回拍照…"
                    Toast.makeText(this, "${batch.size} 张照片已上传到 WMS，请在电脑端提交业务表单", Toast.LENGTH_LONG).show()
                    busy = false
                    status.postDelayed({ if (!isFinishing) finish() }, 1200)
                }
            }.onFailure { error ->
                val closed = error.message.orEmpty().let { it.contains("关闭") || it.contains("closed", true) || it.contains("过期") }
                runOnUiThread {
                    status.text = if (closed) {
                        "上传未完成：${error.message}\n这 ${batch.size} 张都没有上传。请在电脑端重新获取二维码后再扫码上传。"
                    } else {
                        "上传未完成：${error.message}\n这 ${batch.size} 张都没有上传，可点“重试”。网络中断时请先在电脑核对，避免重复上传。"
                    }
                    busy = false
                    choose.isEnabled = !closed && remaining() > 0
                    send.visibility = if (!closed && photos.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
            }
        }
    }

    private fun uploadBatch(batch: List<Photo>, report: (Long) -> Unit): JSONObject {
        val boundary = "Watermark${System.nanoTime()}"
        val heads = batch.mapIndexed { index, photo ->
            val name = photo.name.replace(Regex("[\\r\\n\"\\\\]"), "_")
            val mime = contentResolver.getType(photo.uri) ?: "image/jpeg"
            val lead = if (index == 0) "" else "\r\n"
            "$lead--$boundary\r\nContent-Disposition: form-data; name=\"files[]\"; filename=\"$name\"\r\nContent-Type: $mime\r\n\r\n".toByteArray()
        }
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        val conn = connection("$page/files")
        try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("X-CSRF-TOKEN", csrf)
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(heads.sumOf { it.size.toLong() } + batch.sumOf { it.size } + tail.size)
            conn.outputStream.use { output ->
                val buffer = ByteArray(65536); var sent = 0L; var last = 0L
                batch.forEachIndexed { index, photo ->
                    output.write(heads[index])
                    var written = 0L
                    (contentResolver.openInputStream(photo.uri) ?: error("无法读取照片 ${photo.name}")).use { input ->
                        while (true) {
                            val count = input.read(buffer); if (count < 0) break
                            output.write(buffer, 0, count); sent += count; written += count
                            val now = System.currentTimeMillis()
                            if (now - last > 150) { report(sent); last = now }
                        }
                    }
                    check(written == photo.size) { "照片 ${photo.name} 在上传过程中发生变化，请重新选择" }
                }
                output.write(tail)
                report(sent)
            }
            val code = conn.responseCode
            val response = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            require(code in 200..299) { runCatching { JSONObject(response).optString("message") }.getOrDefault("").ifBlank { "WMS 返回 $code，请重新扫码或重试" } }
            return JSONObject(response)
        } finally { conn.disconnect() }
    }

    private fun size(bytes: Long): String = if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / 1048576.0) else "%.1f KB".format(bytes / 1024.0)
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
