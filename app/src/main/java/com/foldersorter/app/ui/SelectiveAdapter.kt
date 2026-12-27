package com.foldersorter.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.foldersorter.app.R
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.databinding.ItemSelectiveBinding
import androidx.documentfile.provider.DocumentFile
import java.io.File

data class SelectiveRow(
    val key: String,
    val name: String,
    val relPath: String,
    val isDir: Boolean,
    val size: Long,
    val count: Int,
    val mtimeMs: Long,
    val isVideo: Boolean,
    val isPhoto: Boolean,
    val isSaf: Boolean,
    val file: File?,
    val doc: DocumentFile?
)

class SelectiveAdapter(
    private val onToggle: (SelectiveRow, Boolean) -> Unit,
    private val onOpen: (SelectiveRow) -> Unit
) : RecyclerView.Adapter<SelectiveAdapter.VH>() {

    private var rows: List<SelectiveRow> = emptyList()
    private var checkedKeys: Set<String> = emptySet()

    fun submit(newRows: List<SelectiveRow>, checked: Set<String>) {
        rows = newRows
        checkedKeys = checked
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSelectiveBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(rows[position])
    }

    inner class VH(private val binding: ItemSelectiveBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: SelectiveRow) {
            val ctx = binding.root.context
            binding.selCheck.setOnCheckedChangeListener(null)
            binding.selCheck.isChecked = row.key in checkedKeys
            binding.selCheck.setOnCheckedChangeListener { _, isChecked -> onToggle(row, isChecked) }

            binding.selIcon.text = when {
                row.isDir -> "📁"
                row.isVideo -> "🎬"
                row.isPhoto -> "🖼️"
                else -> "📄"
            }
            binding.selName.text = row.name
            binding.selMeta.text = if (row.isDir) {
                if (row.count == 0) "빈 폴더 · 0 B" else "${row.count}개 · ${Formatting.formatSize(row.size)}"
            } else {
                val date = if (row.mtimeMs > 0) " · ${Formatting.formatDate(row.mtimeMs)}" else ""
                "${Formatting.formatSize(row.size)}$date"
            }
            binding.btnOpen.visibility = if (row.isDir) android.view.View.VISIBLE else android.view.View.GONE
            binding.btnOpen.setOnClickListener { onOpen(row) }
            binding.root.setOnClickListener {
                if (row.isDir) {
                    onOpen(row)
                } else {
                    binding.selCheck.isChecked = !binding.selCheck.isChecked
                }
            }
        }
    }
}
