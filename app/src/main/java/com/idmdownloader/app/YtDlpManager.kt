package com.idmdownloader.app

import android.content.Context
import android.os.Environment
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object YtDlpManager {

    private val initialized = AtomicBoolean(false)

    @Synchronized
    fun ensureInit(context: Context) {
        if (initialized.get()) return
        val appContext = context.applicationContext
        YoutubeDL.getInstance().init(appContext)
        FFmpeg.getInstance().init(appContext)
        initialized.set(true)
    }

    fun isSupportedPageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        // Never treat search or homepages as individual video pages
        if (lower.contains("/results") || lower.contains("/search")) return false

        return lower.contains("youtube.com/watch") ||
            lower.contains("youtu.be/") ||
            lower.contains("youtube.com/shorts/") ||
            lower.contains("instagram.com/reel/") ||
            lower.contains("instagram.com/p/") ||
            lower.contains("instagram.com/tv/") ||
            lower.contains("dailymotion.com/video/") ||
            lower.contains("dai.ly/") ||
            lower.contains("facebook.com/watch") ||
            lower.contains("facebook.com/reel/") ||
            (lower.contains("facebook.com/") && lower.contains("/videos/")) ||
            (lower.contains("fb.watch/")) ||
            ((lower.contains("twitter.com/") || lower.contains("x.com/")) && lower.contains("/status/")) ||
            (lower.contains("tiktok.com/") && lower.contains("/video/")) ||
            Regex("https?://(www\\.)?vimeo\\.com/\\d+").containsMatchIn(lower) ||
            (lower.contains("reddit.com/") && lower.contains("/comments/")) ||
            (lower.contains("twitch.tv/videos/") || lower.contains("clips.twitch.tv/")) ||
            (lower.contains("peertube") && lower.contains("/w/"))
    }

    fun buildStandardOptions(pageUrl: String, pageTitle: String): List<QualityOption> {
        val cleanTitle = pageTitle
            .replace(" - YouTube", "")
            .replace("• Instagram", "")
            .trim()
            .ifBlank { "Bravio_Video" }

        return listOf(
            QualityOption(
                label = "1080p Full HD",
                meta = "MP4 • Best Video + Audio (merged)",
                url = pageUrl,
                isHls = false,
                isAudioOnly = false,
                extension = "mp4",
                cookie = null,
                userAgent = "Mozilla/5.0",
                referer = pageUrl,
                suggestedTitle = cleanTitle,
                isYtDlp = true,
                ytDlpFormatId = "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best"
            ),
            QualityOption(
                label = "720p HD",
                meta = "MP4 • Video + Audio",
                url = pageUrl,
                isHls = false,
                isAudioOnly = false,
                extension = "mp4",
                cookie = null,
                userAgent = "Mozilla/5.0",
                referer = pageUrl,
                suggestedTitle = cleanTitle,
                isYtDlp = true,
                ytDlpFormatId = "bestvideo[height<=720]+bestaudio/best[height<=720]/best"
            ),
            QualityOption(
                label = "480p SD",
                meta = "MP4 • Balanced Size",
                url = pageUrl,
                isHls = false,
                isAudioOnly = false,
                extension = "mp4",
                cookie = null,
                userAgent = "Mozilla/5.0",
                referer = pageUrl,
                suggestedTitle = cleanTitle,
                isYtDlp = true,
                ytDlpFormatId = "bestvideo[height<=480]+bestaudio/best[height<=480]/best"
            ),
            QualityOption(
                label = "360p Standard",
                meta = "MP4 • Low Data",
                url = pageUrl,
                isHls = false,
                isAudioOnly = false,
                extension = "mp4",
                cookie = null,
                userAgent = "Mozilla/5.0",
                referer = pageUrl,
                suggestedTitle = cleanTitle,
                isYtDlp = true,
                ytDlpFormatId = "bestvideo[height<=360]+bestaudio/best[height<=360]/best"
            ),
            QualityOption(
                label = "Audio Only (MP3)",
                meta = "MP3 • High Quality Audio",
                url = pageUrl,
                isHls = false,
                isAudioOnly = true,
                extension = "mp3",
                cookie = null,
                userAgent = "Mozilla/5.0",
                referer = pageUrl,
                suggestedTitle = cleanTitle,
                isYtDlp = true,
                ytDlpFormatId = "bestaudio/best"
            )
        )
    }

    private fun exportCookiesFile(context: Context, pageUrl: String): File? {
        return try {
            val cookieManager = android.webkit.CookieManager.getInstance()
            val uri = android.net.Uri.parse(pageUrl)
            val host = uri.host ?: return null
            val rawCookies = cookieManager.getCookie(pageUrl)
                ?: cookieManager.getCookie("https://$host")
                ?: return null
            if (rawCookies.isBlank()) return null

            val domain = if (host.startsWith("www.")) host.removePrefix("www.") else host
            val dotDomain = if (domain.startsWith(".")) domain else ".$domain"
            val cookieFile = File(context.cacheDir, "bravio_cookies_${System.currentTimeMillis()}.txt")
            val sb = StringBuilder("# Netscape HTTP Cookie File\n")
            rawCookies.split(";").forEach { part ->
                val trimmed = part.trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx > 0) {
                    val name = trimmed.substring(0, eqIdx).trim()
                    val value = trimmed.substring(eqIdx + 1).trim()
                    sb.append(dotDomain).append("\tTRUE\t/\tTRUE\t0\t")
                        .append(name).append("\t").append(value).append("\n")
                }
            }
            cookieFile.writeText(sb.toString())
            cookieFile
        } catch (_: Exception) {
            null
        }
    }

    fun download(
        context: Context,
        item: DownloadItem,
        option: QualityOption,
        onProgress: (Int, String) -> Unit
    ): File {
        ensureInit(context)

        val outDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Bravio"
        )
        if (!outDir.exists()) outDir.mkdirs()

        val baseName = option.suggestedTitle
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "video" }
            .take(50)
        val suffix = "${option.label.replace(" ", "_")}_${System.currentTimeMillis() % 10000}"
        val template = File(outDir, "${baseName}_${suffix}.%(ext)s").absolutePath

        val cookieFile = exportCookiesFile(context, option.url)

        val request = YoutubeDLRequest(option.url).apply {
            addOption("-o", template)
            addOption("--no-playlist")
            addOption("--no-check-certificates")
            addOption("--no-warnings")
            addOption("--concurrent-fragments", "16")
            addOption("--http-chunk-size", "10M")
            addOption("--buffer-size", "64K")
            addOption("--retries", "5")
            addOption("--fragment-retries", "5")
            addOption("--referer", option.referer ?: option.url)
            addOption("--user-agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            if (cookieFile != null && cookieFile.exists()) {
                addOption("--cookies", cookieFile.absolutePath)
            }
            if (option.isAudioOnly) {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "0")
            } else {
                addOption("-f", option.ytDlpFormatId ?: "best[height<=1080]/best")
                addOption("--merge-output-format", "mp4")
            }
        }

        try {
            YoutubeDL.getInstance().execute(request) { progress, etaInSeconds, line ->
                val pct = progress.toInt().coerceIn(0, 100)
                val status = if (etaInSeconds > 0) {
                    "Downloading • $pct% • ETA ${etaInSeconds}s"
                } else {
                    "Downloading • $pct%"
                }
                onProgress(pct, status)
            }
        } finally {
            try { cookieFile?.delete() } catch (_: Exception) {}
        }

        val expectedExt = if (option.isAudioOnly) "mp3" else "mp4"
        val matching = outDir.listFiles()
            ?.filter { it.name.startsWith("${baseName}_${suffix}") }
            ?.maxByOrNull { it.lastModified() }
        return matching ?: File(outDir, "${baseName}_${suffix}.$expectedExt")
    }
}
