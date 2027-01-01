package com.idmdownloader.app

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object QualityBottomSheet {

    fun showYtDlp(context: Context, pageUrl: String, pageTitle: String) {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_quality, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvSheetTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvSheetSubtitle)
        val progress = view.findViewById<ProgressBar>(R.id.sheetProgress)
        val rv = view.findViewById<RecyclerView>(R.id.rvQualities)
        rv.layoutManager = LinearLayoutManager(context)

        tvTitle.text = "Select Download Quality"
        tvSubtitle.text = pageTitle.ifBlank { pageUrl }
        progress.visibility = View.GONE

        val options = YtDlpManager.buildStandardOptions(pageUrl, pageTitle)
        val adapter = QualityAdapter(options) { selected ->
            VideoDownloadManager.startDownload(context, selected)
            Toast.makeText(context, "Downloading: ${selected.label}", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        rv.adapter = adapter
        dialog.show()
    }

    fun show(context: Context, detectedVideos: List<DetectedVideo>) {
        if (detectedVideos.isEmpty()) return

        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_quality, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvSheetTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvSheetSubtitle)
        val progress = view.findViewById<ProgressBar>(R.id.sheetProgress)
        val rv = view.findViewById<RecyclerView>(R.id.rvQualities)
        rv.layoutManager = LinearLayoutManager(context)

        val primaryVideo = detectedVideos.first()
        tvTitle.text = "Select Download Quality"
        tvSubtitle.text = primaryVideo.title.ifBlank { "Choose video resolution or audio only" }

        val options = mutableListOf<QualityOption>()
        val adapter = QualityAdapter(options) { selected ->
            VideoDownloadManager.startDownload(context, selected)
            Toast.makeText(context, "Downloading: ${selected.label}", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        rv.adapter = adapter

        CoroutineScope(Dispatchers.Main).launch {
            val resolved = withContext(Dispatchers.IO) {
                resolveOptions(detectedVideos)
            }
            progress.visibility = View.GONE
            options.clear()
            options.addAll(resolved)
            adapter.notifyDataSetChanged()
        }

        dialog.show()
    }

    private fun resolveOptions(detectedVideos: List<DetectedVideo>): List<QualityOption> {
        val videoOptions = mutableListOf<QualityOption>()
        var audioOption: QualityOption? = null

        // Pass 1: Try parsing HLS master playlists first to get real resolutions (up to 1080p)
        for (video in detectedVideos.filter { it.isHls }) {
            try {
                val req = VideoDownloadManager.buildRequest(
                    video.url, video.cookie, video.userAgent, video.referer
                )
                val playlist = VideoDownloadManager.httpClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) res.body?.string() else null
                }
                if (!playlist.isNullOrBlank()) {
                    val variants = HlsParser.parseMasterPlaylist(playlist, video.url)
                    if (variants.isNotEmpty()) {
                        // Sort from highest (1080p) to lowest for clean UX
                        val sorted = variants.sortedByDescending { it.height }
                        for (v in sorted) {
                            val qualityTag = when {
                                v.height >= 1080 -> "1080p Full HD"
                                v.height >= 720 -> "720p HD"
                                v.height >= 540 -> "540p Medium"
                                v.height >= 360 -> "360p Standard"
                                v.height > 0 -> "${v.height}p Data Saver"
                                else -> v.resolutionLabel
                            }
                            if (videoOptions.none { it.label == qualityTag }) {
                                videoOptions.add(
                                    QualityOption(
                                        label = qualityTag,
                                        meta = "MP4 Video • Best quality up to 1080p",
                                        url = v.url,
                                        isHls = true,
                                        isAudioOnly = false,
                                        extension = "mp4",
                                        cookie = video.cookie,
                                        userAgent = video.userAgent,
                                        referer = video.referer,
                                        suggestedTitle = video.title
                                    )
                                )
                            }
                        }
                        if (audioOption == null) {
                            val lowest = variants.minByOrNull { if (it.height > 0) it.height else Int.MAX_VALUE }
                                ?: variants.first()
                            audioOption = QualityOption(
                                label = "Audio Only (M4A)",
                                meta = "Smallest size • Audio stream",
                                url = lowest.url,
                                isHls = true,
                                isAudioOnly = true,
                                extension = "m4a",
                                cookie = video.cookie,
                                userAgent = video.userAgent,
                                referer = video.referer,
                                suggestedTitle = video.title
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // If a master HLS playlist gave us real resolutions, skip redundant fallback HLS sub-playlists!
        if (videoOptions.isNotEmpty()) {
            val combined = mutableListOf<QualityOption>()
            combined.addAll(videoOptions)
            audioOption?.let { combined.add(it) }
            return combined
        }

        // Pass 2: Direct MP4/WebM or single HLS stream fallback
        for (video in detectedVideos.take(2)) {
            if (video.isHls) {
                videoOptions.add(
                    QualityOption(
                        label = "Video (Auto Quality)",
                        meta = "MP4 • Detected HLS stream",
                        url = video.url,
                        isHls = true,
                        isAudioOnly = false,
                        extension = "mp4",
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                )
                if (audioOption == null) {
                    audioOption = QualityOption(
                        label = "Audio Only (M4A)",
                        meta = "Save audio stream only",
                        url = video.url,
                        isHls = true,
                        isAudioOnly = true,
                        extension = "m4a",
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                }
            } else {
                var sizeText = "Direct Video"
                try {
                    val headReq = VideoDownloadManager.buildRequest(
                        video.url, video.cookie, video.userAgent, video.referer
                    ).newBuilder().head().build()
                    VideoDownloadManager.httpClient.newCall(headReq).execute().use { res ->
                        val len = res.header("Content-Length")?.toLongOrNull() ?: -1L
                        if (len > 0) sizeText = VideoDownloadManager.formatBytes(len)
                    }
                } catch (_: Exception) {
                }

                val ext = when {
                    video.url.contains(".webm", ignoreCase = true) -> "webm"
                    video.url.contains(".mov", ignoreCase = true) -> "mov"
                    else -> "mp4"
                }

                videoOptions.add(
                    QualityOption(
                        label = "Video (${ext.uppercase()})",
                        meta = "$sizeText • Direct Download",
                        url = video.url,
                        isHls = false,
                        isAudioOnly = false,
                        extension = ext,
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                )
                if (audioOption == null) {
                    audioOption = QualityOption(
                        label = "Audio Only (M4A)",
                        meta = "Save as audio • $sizeText",
                        url = video.url,
                        isHls = false,
                        isAudioOnly = true,
                        extension = "m4a",
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                }
            }
        }

        audioOption?.let { videoOptions.add(it) }
        return videoOptions
    }

    private class QualityAdapter(
        private val items: List<QualityOption>,
        private val onClick: (QualityOption) -> Unit
    ) : RecyclerView.Adapter<QualityAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.ivFormatIcon)
            val label: TextView = v.findViewById(R.id.tvQualityLabel)
            val meta: TextView = v.findViewById(R.id.tvQualityMeta)
            val btn: MaterialButton = v.findViewById(R.id.btnStartDownload)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_quality, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.label.text = item.label
            holder.meta.text = item.meta
            holder.icon.setImageResource(
                if (item.isAudioOnly) android.R.drawable.ic_lock_silent_mode_off
                else android.R.drawable.ic_media_play
            )
            holder.btn.setOnClickListener { onClick(item) }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
