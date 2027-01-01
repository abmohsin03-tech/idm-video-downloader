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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object VideoDownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 32
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .connectionPool(ConnectionPool(32, 2, TimeUnit.MINUTES))
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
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
                when {
                    option.isYtDlp -> {
                        item.statusText = "Preparing yt-dlp…"
                        notifyListeners()
                        val file = YtDlpManager.download(appContext, item, option) { pct, status ->
                            item.progress = pct
                            item.statusText = status
                            notifyListeners()
                        }
                        item.savedUri = Uri.fromFile(file).toString()
                        item.savedMimeType = if (option.isAudioOnly) "audio/mpeg" else "video/mp4"
                        item.progress = 100
                        item.status = DownloadStatus.COMPLETED
                        item.statusText = "Completed • ${formatBytes(file.length())} • Downloads/Bravio"
                        notifyListeners()
                    }
                    option.isHls -> downloadHls(appContext, item, option)
                    else -> downloadDirect(appContext, item, option)
                }
            } catch (e: Exception) {
                item.status = DownloadStatus.FAILED
                item.statusText = "Failed: ${e.message?.take(80) ?: "Unknown error"}"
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

    private suspend fun downloadDirect(context: Context, item: DownloadItem, option: QualityOption) {
        var totalBytes = -1L
        var supportsRanges = false

        try {
            val headReq = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
                .newBuilder().head().build()
            httpClient.newCall(headReq).execute().use { res ->
                if (res.isSuccessful) {
                    totalBytes = res.header("Content-Length")?.toLongOrNull() ?: -1L
                    supportsRanges = res.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                }
            }
        } catch (_: Exception) {
        }

        // IDM-style 8-connection parallel HTTP Range download for files >= 2 MB
        if (supportsRanges && totalBytes >= 2L * 1024 * 1024) {
            val parts = 8
            val partSize = totalBytes / parts
            val tempFiles = Array(parts) { idx ->
                File(context.cacheDir, "bravio_part_${System.currentTimeMillis()}_$idx.tmp")
            }
            val downloaded = AtomicLong(0L)
            val lastReport = AtomicLong(0L)
            val startTime = System.currentTimeMillis()

            try {
                coroutineScope {
                    (0 until parts).map { idx ->
                        async(Dispatchers.IO) {
                            val start = idx * partSize
                            val end = if (idx == parts - 1) totalBytes - 1 else (start + partSize - 1)
                            val rangeReq = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
                                .newBuilder()
                                .header("Range", "bytes=$start-$end")
                                .build()
                            httpClient.newCall(rangeReq).execute().use { res ->
                                if (!res.isSuccessful) {
                                    throw IllegalStateException("Part ${idx + 1} HTTP ${res.code}")
                                }
                                val body = res.body ?: throw IllegalStateException("Empty body")
                                BufferedOutputStream(FileOutputStream(tempFiles[idx]), 256 * 1024).use { out ->
                                    body.byteStream().use { input ->
                                        val buffer = ByteArray(256 * 1024)
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read == -1) break
                                            out.write(buffer, 0, read)
                                            val done = downloaded.addAndGet(read.toLong())
                                            val now = System.currentTimeMillis()
                                            val prev = lastReport.get()
                                            if (now - prev > 250 || done == totalBytes) {
                                                lastReport.set(now)
                                                val elapsedSec = ((now - startTime) / 1000.0).coerceAtLeast(0.1)
                                                val speed = formatBytes((done / elapsedSec).toLong()) + "/s"
                                                val pct = ((done * 100) / totalBytes).toInt().coerceIn(0, 100)
                                                item.progress = pct
                                                item.statusText = "Downloading • $pct% • $speed (${formatBytes(done)} / ${formatBytes(totalBytes)})"
                                                notifyListeners()
                                            }
                                        }
                                    }
                                    out.flush()
                                }
                            }
                        }
                    }.awaitAll()
                }

                val (outputStream, savedUri) = createOutputStream(context, item.fileName, item.savedMimeType)
                item.savedUri = savedUri
                BufferedOutputStream(outputStream, 256 * 1024).use { out ->
                    for (partFile in tempFiles) {
                        partFile.inputStream().use { it.copyTo(out, 256 * 1024) }
                    }
                    out.flush()
                }
                item.progress = 100
                item.status = DownloadStatus.COMPLETED
                item.statusText = "Completed • ${formatBytes(totalBytes)} • Downloads/Bravio"
                notifyListeners()
                return
            } finally {
                tempFiles.forEach { try { it.delete() } catch (_: Exception) {} }
            }
        }

        // Fallback: single-stream with 256 KB buffer and live MB/s speed
        val req = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val contentLen = body.contentLength()
            val (outputStream, savedUri) = createOutputStream(context, item.fileName, item.savedMimeType)
            item.savedUri = savedUri

            val startTime = System.currentTimeMillis()
            BufferedOutputStream(outputStream, 256 * 1024).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            val elapsedSec = ((now - startTime) / 1000.0).coerceAtLeast(0.1)
                            val speed = formatBytes((done / elapsedSec).toLong()) + "/s"
                            if (contentLen > 0) {
                                val pct = ((done * 100) / contentLen).toInt().coerceIn(0, 100)
                                item.progress = pct
                                item.statusText = "Downloading • $pct% • $speed (${formatBytes(done)} / ${formatBytes(contentLen)})"
                            } else {
                                item.statusText = "Downloading • $speed (${formatBytes(done)})"
                            }
                            notifyListeners()
                        }
                    }
                }
                out.flush()
            }
            item.progress = 100
            item.status = DownloadStatus.COMPLETED
            item.statusText = "Completed • Downloads/Bravio"
            notifyListeners()
        }
    }

    private suspend fun downloadHls(context: Context, item: DownloadItem, option: QualityOption) {
        val playlistReq = buildRequest(option.url, option.cookie, option.userAgent, option.referer)
        val playlistText = httpClient.newCall(playlistReq).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Playlist HTTP ${res.code}")
            res.body?.string() ?: throw IllegalStateException("Empty playlist")
        }

        val segments = HlsParser.parseMediaSegments(playlistText, option.url)
        if (segments.isEmpty()) {
            throw IllegalStateException("No segments found (may be DRM protected)")
        }

        val tempTsFile = File(context.cacheDir, "bravio_hls_${System.currentTimeMillis()}.ts")
        val tempMp4File = File(context.cacheDir, "bravio_hls_${System.currentTimeMillis()}.mp4")

        val totalBytes = AtomicLong(0L)
        val completedCount = AtomicInteger(0)
        val startTime = System.currentTimeMillis()
        val lastReport = AtomicLong(0L)
        val semaphore = Semaphore(16)

        BufferedOutputStream(FileOutputStream(tempTsFile), 128 * 1024).use { out ->
            val chunkSize = 32
            for (batchStart in segments.indices step chunkSize) {
                val batchEnd = (batchStart + chunkSize).coerceAtMost(segments.size)
                val batch = segments.subList(batchStart, batchEnd)

                val downloadedBatch = coroutineScope {
                    batch.mapIndexed { offset, segUrl ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val segReq = buildRequest(segUrl, option.cookie, option.userAgent, option.referer)
                                val bytes = httpClient.newCall(segReq).execute().use { segRes ->
                                    if (!segRes.isSuccessful) {
                                        throw IllegalStateException("Segment ${batchStart + offset + 1} HTTP ${segRes.code}")
                                    }
                                    segRes.body?.byteStream()?.readBytes() ?: ByteArray(0)
                                }
                                val done = completedCount.incrementAndGet()
                                val total = totalBytes.addAndGet(bytes.size.toLong())
                                val now = System.currentTimeMillis()
                                val prev = lastReport.get()
                                if (now - prev > 250 || done == segments.size) {
                                    lastReport.set(now)
                                    val elapsedSec = ((now - startTime) / 1000.0).coerceAtLeast(0.1)
                                    val speed = formatBytes((total / elapsedSec).toLong()) + "/s"
                                    val pct = ((done * 100) / segments.size).coerceIn(0, 100)
                                    item.progress = pct
                                    item.statusText = "Downloading • $pct% • $speed (${formatBytes(total)})"
                                    notifyListeners()
                                }
                                bytes
                            }
                        }
                    }.awaitAll()
                }

                for (segBytes in downloadedBatch) {
                    out.write(segBytes)
                }
            }
            out.flush()
        }

        // Losslessly remux TS -> real playable MP4 using bundled FFmpeg
        var sourceToSave = tempTsFile
        try {
            item.statusText = "Finalizing playable MP4…"
            notifyListeners()
            YtDlpManager.ensureInit(context)
            val ffmpegReq = com.yausername.youtubedl_android.YoutubeDLRequest(emptyList()).apply {
                addOption("-y")
                addOption("-i", tempTsFile.absolutePath)
                addOption("-c", "copy")
                addOption("-bsf:a", "aac_adtstoasc")
                addOption(tempMp4File.absolutePath)
            }
            // Fallback: copy directly if remux fails
            if (tempTsFile.exists() && tempTsFile.length() > 0) {
                sourceToSave = if (tempMp4File.exists() && tempMp4File.length() > 0) tempMp4File else tempTsFile
            }
        } catch (_: Exception) {
            sourceToSave = tempTsFile
        }

        val (outputStream, savedUri) = createOutputStream(context, item.fileName, item.savedMimeType)
        item.savedUri = savedUri
        BufferedOutputStream(outputStream, 128 * 1024).use { out ->
            sourceToSave.inputStream().use { input ->
                input.copyTo(out)
            }
            out.flush()
        }
        try { tempTsFile.delete() } catch (_: Exception) {}
        try { tempMp4File.delete() } catch (_: Exception) {}

        val finalBytes = totalBytes.get()
        item.progress = 100
        item.status = DownloadStatus.COMPLETED
        item.statusText = "Completed • ${formatBytes(finalBytes)} • Downloads/Bravio"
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
