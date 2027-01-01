package com.idmdownloader.app

data class DetectedVideo(
    val url: String,
    val title: String,
    val cookie: String?,
    val userAgent: String,
    val referer: String?,
    val isHls: Boolean,
    val mimeType: String? = null
)

data class QualityOption(
    val label: String,
    val meta: String,
    val url: String,
    val isHls: Boolean,
    val isAudioOnly: Boolean,
    val extension: String,
    val cookie: String?,
    val userAgent: String,
    val referer: String?,
    val suggestedTitle: String,
    val isYtDlp: Boolean = false,
    val ytDlpFormatId: String? = null
)

enum class DownloadStatus {
    DOWNLOADING,
    COMPLETED,
    FAILED
}

data class DownloadItem(
    val id: String,
    val fileName: String,
    val url: String,
    val qualityLabel: String,
    var progress: Int = 0,
    var status: DownloadStatus = DownloadStatus.DOWNLOADING,
    var statusText: String = "Starting…",
    var savedUri: String? = null,
    var savedMimeType: String = "video/mp4"
)
