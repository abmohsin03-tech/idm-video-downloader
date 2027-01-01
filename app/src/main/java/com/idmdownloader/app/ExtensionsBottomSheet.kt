package com.idmdownloader.app

import android.app.AlertDialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial

object ExtensionsBottomSheet {

    fun show(context: Context, onChanged: () -> Unit) {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_extensions, null)
        dialog.setContentView(view)

        val rv = view.findViewById<RecyclerView>(R.id.rvExtensions)
        rv.layoutManager = LinearLayoutManager(context)

        val items = ExtensionsManager.getAllExtensions(context)
        lateinit var adapter: ExtAdapter
        adapter = ExtAdapter(
            items = items,
            onToggle = { ext, enabled ->
                ExtensionsManager.setEnabled(context, ext.id, enabled)
                onChanged()
            },
            onDelete = { ext ->
                ExtensionsManager.removeCustomExtension(context, ext.id)
                items.clear()
                items.addAll(ExtensionsManager.getAllExtensions(context))
                adapter.notifyDataSetChanged()
                onChanged()
                Toast.makeText(context, "Removed ${ext.name}", Toast.LENGTH_SHORT).show()
            }
        )
        rv.adapter = adapter

        view.findViewById<MaterialButton>(R.id.btnAddScript).setOnClickListener {
            showAddCustomDialog(context) {
                items.clear()
                items.addAll(ExtensionsManager.getAllExtensions(context))
                adapter.notifyDataSetChanged()
                onChanged()
            }
        }

        dialog.show()
    }

    private fun showAddCustomDialog(context: Context, onAdded: () -> Unit) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etName = EditText(context).apply {
            hint = "Extension name"
        }
        val etScript = EditText(context).apply {
            hint = "Paste JavaScript userscript code…"
            minLines = 4
        }
        container.addView(etName)
        container.addView(etScript)

        AlertDialog.Builder(context)
            .setTitle("Add Custom Extension")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val name = etName.text.toString()
                val script = etScript.text.toString()
                if (script.isNotBlank()) {
                    ExtensionsManager.addCustomExtension(context, name, script)
                    onAdded()
                    Toast.makeText(context, "Extension added", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private class ExtAdapter(
        private val items: List<BravioExtension>,
        private val onToggle: (BravioExtension, Boolean) -> Unit,
        private val onDelete: (BravioExtension) -> Unit
    ) : RecyclerView.Adapter<ExtAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvExtName)
            val desc: TextView = v.findViewById(R.id.tvExtDesc)
            val sw: SwitchMaterial = v.findViewById(R.id.swExtEnabled)
            val del: ImageButton = v.findViewById(R.id.btnDeleteExt)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_extension, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ext = items[position]
            holder.name.text = ext.name
            holder.desc.text = ext.description
            holder.sw.setOnCheckedChangeListener(null)
            holder.sw.isChecked = ext.enabled
            holder.sw.setOnCheckedChangeListener { _, isChecked ->
                ext.enabled = isChecked
                onToggle(ext, isChecked)
            }
            holder.del.visibility = if (ext.isCustom) View.VISIBLE else View.GONE
            holder.del.setOnClickListener { onDelete(ext) }
        }

        override fun getItemCount(): Int = items.size
    }
}
