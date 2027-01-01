package com.idmdownloader.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

class DownloadsActivity : AppCompatActivity() {

    private lateinit var rvDownloads: RecyclerView
    private lateinit var layoutEmpty: LinearLayout
    private lateinit var adapter: DownloadsAdapter

    private val updateListener: () -> Unit = {
        runOnUiThread {
            refreshList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)

        findViewById<ImageButton>(R.id.btnBackDownloads).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnClearAll).setOnClickListener {
            VideoDownloadManager.downloads.removeAll { it.status != DownloadStatus.DOWNLOADING }
            refreshList()
            Toast.makeText(this, "Cleared completed downloads", Toast.LENGTH_SHORT).show()
        }

        layoutEmpty = findViewById(R.id.layoutEmpty)
        rvDownloads = findViewById(R.id.rvDownloads)
        rvDownloads.layoutManager = LinearLayoutManager(this)

        adapter = DownloadsAdapter(
            onOpen = { item -> openFile(item) },
            onShare = { item -> shareFile(item) },
            onDelete = { item ->
                VideoDownloadManager.removeDownload(item)
                refreshList()
            }
        )
        rvDownloads.adapter = adapter
        refreshList()
    }

    override fun onStart() {
        super.onStart()
        VideoDownloadManager.addListener(updateListener)
        refreshList()
    }

    override fun onStop() {
        super.onStop()
        VideoDownloadManager.removeListener(updateListener)
    }

    private fun refreshList() {
        val list = VideoDownloadManager.downloads.toList()
        adapter.submitList(list)
        layoutEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        rvDownloads.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun resolveShareableUri(uriStr: String): Uri {
        val parsed = Uri.parse(uriStr)
        return if (parsed.scheme == "file" && !parsed.path.isNullOrBlank()) {
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                java.io.File(parsed.path!!)
            )
        } else {
            parsed
        }
    }

    private fun openFile(item: DownloadItem) {
        val uriStr = item.savedUri
        if (uriStr.isNullOrBlank()) {
            Toast.makeText(this, "File not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val contentUri = resolveShareableUri(uriStr)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, item.savedMimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No app found to play this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareFile(item: DownloadItem) {
        val uriStr = item.savedUri
        if (uriStr.isNullOrBlank()) {
            Toast.makeText(this, "File not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val contentUri = resolveShareableUri(uriStr)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = item.savedMimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share via"))
        } catch (_: Exception) {
            Toast.makeText(this, "Could not share file", Toast.LENGTH_SHORT).show()
        }
    }

    private class DownloadsAdapter(
        private val onOpen: (DownloadItem) -> Unit,
        private val onShare: (DownloadItem) -> Unit,
        private val onDelete: (DownloadItem) -> Unit
    ) : RecyclerView.Adapter<DownloadsAdapter.VH>() {

        private var items: List<DownloadItem> = emptyList()

        fun submitList(newItems: List<DownloadItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.ivItemIcon)
            val name: TextView = v.findViewById(R.id.tvFileName)
            val badge: TextView = v.findViewById(R.id.tvQualityBadge)
            val status: TextView = v.findViewById(R.id.tvStatus)
            val pb: ProgressBar = v.findViewById(R.id.pbDownload)
            val btnOpen: MaterialButton = v.findViewById(R.id.btnOpen)
            val btnShare: MaterialButton = v.findViewById(R.id.btnShare)
            val btnDelete: MaterialButton = v.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isAudio = item.savedMimeType.startsWith("audio/")
            holder.icon.setImageResource(
                if (isAudio) android.R.drawable.ic_lock_silent_mode_off
                else android.R.drawable.ic_media_play
            )
            holder.name.text = item.fileName
            holder.badge.text = item.qualityLabel
            holder.status.text = item.statusText
            holder.pb.progress = item.progress
            holder.pb.visibility = if (item.status == DownloadStatus.COMPLETED) View.GONE else View.VISIBLE
            val ready = item.status == DownloadStatus.COMPLETED
            holder.btnOpen.isEnabled = ready
            holder.btnShare.isEnabled = ready
            holder.btnOpen.setOnClickListener { onOpen(item) }
            holder.btnShare.setOnClickListener { onShare(item) }
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
