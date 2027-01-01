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
        tvTitle.text = "Download Video"
        tvSubtitle.text = primaryVideo.title.ifBlank { primaryVideo.url }

        val options = mutableListOf<QualityOption>()
        val adapter = QualityAdapter(options) { selected ->
            VideoDownloadManager.startDownload(context, selected)
            Toast.makeText(context, "Download started: ${selected.label}", Toast.LENGTH_SHORT).show()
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
        val result = mutableListOf<QualityOption>()

        for (video in detectedVideos.take(4)) {
            if (video.isHls) {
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
                            for (v in variants) {
                                result.add(
                                    QualityOption(
                                        label = "${v.resolutionLabel} Video",
                                        meta = "HLS Stream • up to 1080p",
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
                            // Lowest bitrate variant as Audio-Only fallback option
                            val lowest = variants.first()
                            result.add(
                                QualityOption(
                                    label = "Audio Only",
                                    meta = "M4A / Lowest stream audio",
                                    url = lowest.url,
                                    isHls = true,
                                    isAudioOnly = true,
                                    extension = "m4a",
                                    cookie = video.cookie,
                                    userAgent = video.userAgent,
                                    referer = video.referer,
                                    suggestedTitle = video.title
                                )
                            )
                            continue
                        }
                    }
                } catch (_: Exception) {
                    // Fall through to single HLS option
                }

                result.add(
                    QualityOption(
                        label = "HLS Video",
                        meta = "Stream • M3U8",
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
                result.add(
                    QualityOption(
                        label = "Audio Only",
                        meta = "M4A Audio Stream",
                        url = video.url,
                        isHls = true,
                        isAudioOnly = true,
                        extension = "m4a",
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                )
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

                result.add(
                    QualityOption(
                        label = "Video ($ext)".uppercase(),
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
                result.add(
                    QualityOption(
                        label = "Audio Only",
                        meta = "Save as M4A • $sizeText",
                        url = video.url,
                        isHls = false,
                        isAudioOnly = true,
                        extension = "m4a",
                        cookie = video.cookie,
                        userAgent = video.userAgent,
                        referer = video.referer,
                        suggestedTitle = video.title
                    )
                )
            }
        }

        return result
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
