package com.idmdownloader.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

class DownloadsActivity : AppCompatActivity() {

    private lateinit var rvDownloads: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var adapter: DownloadsAdapter

    private val updateListener: () -> Unit = {
        runOnUiThread {
            refreshList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        tvEmpty = findViewById(R.id.tvEmpty)
        rvDownloads = findViewById(R.id.rvDownloads)
        rvDownloads.layoutManager = LinearLayoutManager(this)

        adapter = DownloadsAdapter(
            onOpen = { item -> openFile(item) },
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
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openFile(item: DownloadItem) {
        val uriStr = item.savedUri
        if (uriStr.isNullOrBlank()) {
            Toast.makeText(this, "File not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriStr), item.savedMimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No app found to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private class DownloadsAdapter(
        private val onOpen: (DownloadItem) -> Unit,
        private val onDelete: (DownloadItem) -> Unit
    ) : RecyclerView.Adapter<DownloadsAdapter.VH>() {

        private var items: List<DownloadItem> = emptyList()

        fun submitList(newItems: List<DownloadItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvFileName)
            val status: TextView = v.findViewById(R.id.tvStatus)
            val pb: ProgressBar = v.findViewById(R.id.pbDownload)
            val btnOpen: MaterialButton = v.findViewById(R.id.btnOpen)
            val btnDelete: MaterialButton = v.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.name.text = item.fileName
            holder.status.text = item.statusText
            holder.pb.progress = item.progress
            holder.pb.visibility = if (item.status == DownloadStatus.COMPLETED) View.GONE else View.VISIBLE
            holder.btnOpen.isEnabled = item.status == DownloadStatus.COMPLETED
            holder.btnOpen.setOnClickListener { onOpen(item) }
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
