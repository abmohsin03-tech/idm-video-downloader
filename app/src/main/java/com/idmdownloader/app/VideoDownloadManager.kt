package com.idmdownloader.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

object VideoDownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    val downloads = CopyOnWriteArrayList<DownloadItem>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { it.invoke() }
    }

    fun buildRequest(url: String, cookie: String?, userAgent: String, referer: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
        if (!cookie.isNullOrBlank()) {
            builder.header("Cookie", cookie)
        }
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        return builder.build()
    }

    fun startDownload(context: Context, option: QualityOption) {
        val safeBase = option.suggestedTitle
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "video" }
            .take(50)
        val fileName = "${safeBase}_${option.label.replace(" ", "_")}_${System.currentTimeMillis() % 10000}.${option.extension}"
        val mimeType = if (option.isAudioOnly) "audio/mp4" else "video/mp4"

        val item = DownloadItem(
            id = UUID.randomUUID().toString(),
            fileName = fileName,
            url = option.url,
            qualityLabel = option.label,
            progress = 0,
            status = DownloadStatus.DOWNLOADING,
            statusText = "Connecting…",
            savedMimeType = mimeType
        )
        downloads.add(0, item)
        notifyListeners()

        val appContext = context.applicationContext
        try {
            DownloadService.start(appContext)
        } catch (_: Exception) {
        }
        scope.launch {
            try {
                if (option.isHls) {
                    downloadHls(appContext, item, option)
                } else {
                    downloadDirect(appContext, item, option)
                }
            } catch (e: Exception) {
                item.status = DownloadStatus.FAILED
                item.statusText = "Failed: ${e.message?.take(60) ?: "Unknown error"}"
                notifyListeners()
            }
        }
    }

    private fun createOutputStream(context: Context, fileName: String, mimeType: String): Pair<OutputStream, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/StreamCatch")
            }
            val uri: Uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create MediaStore file")
            val os = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open output stream")
            Pair(os, uri.toString())
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "StreamCatch"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            Pair(FileOutputStream(file), Uri.fromFile(file).toString())
        }
    }

    private fun downloadDirect(context: Context, item: DownloadItem, option: QualityOption) {
        val req = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val totalBytes = body.contentLength()
            val (outputStream, savedUri) = createOutputStream(context, item.fileName, item.savedMimeType)
            item.savedUri = savedUri

            outputStream.use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                                item.progress = pct
                                item.statusText = "Downloading • $pct% (${formatBytes(downloaded)} / ${formatBytes(totalBytes)})"
                            } else {
                                item.statusText = "Downloading • ${formatBytes(downloaded)}"
                            }
                            notifyListeners()
                        }
                    }
                }
            }
            item.progress = 100
            item.status = DownloadStatus.COMPLETED
            item.statusText = "Completed • Saved in Downloads/StreamCatch"
            notifyListeners()
        }
    }

    private fun downloadHls(context: Context, item: DownloadItem, option: QualityOption) {
        val playlistReq = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
        val playlistText = httpClient.newCall(playlistReq).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Playlist HTTP ${res.code}")
            res.body?.string() ?: throw IllegalStateException("Empty playlist")
        }

        val segments = HlsParser.parseMediaSegments(playlistText, option.url)
        if (segments.isEmpty()) {
            throw IllegalStateException("No segments found (may be DRM protected)")
        }

        val (outputStream, savedUri) = createOutputStream(context, item.fileName, item.savedMimeType)
        item.savedUri = savedUri

        var totalBytes = 0L
        outputStream.use { out ->
            segments.forEachIndexed { index, segUrl ->
                val segReq = buildRequest(segUrl, option.cookie, option.userAgent, option.referer)
                httpClient.newCall(segReq).execute().use { segRes ->
                    if (!segRes.isSuccessful) throw IllegalStateException("Segment ${index + 1} HTTP ${segRes.code}")
                    val bytes = segRes.body?.byteStream()?.readBytes() ?: ByteArray(0)
                    out.write(bytes)
                    totalBytes += bytes.size
                }
                val pct = (((index + 1) * 100) / segments.size).coerceIn(0, 100)
                item.progress = pct
                item.statusText = "Downloading • $pct% (${index + 1}/${segments.size} parts • ${formatBytes(totalBytes)})"
                notifyListeners()
            }
        }

        item.progress = 100
        item.status = DownloadStatus.COMPLETED
        item.statusText = "Completed • ${formatBytes(totalBytes)} • Downloads/StreamCatch"
        notifyListeners()
    }

    fun removeDownload(item: DownloadItem) {
        downloads.remove(item)
        notifyListeners()
    }

    fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 * 1024 -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
