package com.foldersorter.app.ui

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import com.foldersorter.app.R
import com.foldersorter.app.core.FileUtil
import com.foldersorter.app.core.Names
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.databinding.DialogFolderPickerBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** 앱 안에서 쓰는 간단한 폴더 선택기 (File 경로용) */
object FolderPicker {
    fun show(context: Context, startDir: File, title: String, onPick: (File) -> Unit) {
        val binding = DialogFolderPickerBinding.inflate(LayoutInflater.from(context))
        var current = normalizeStart(context, startDir)
        val adapter = ArrayAdapter<String>(context, R.layout.item_simple_row)
        binding.pickerList.adapter = adapter

        fun refresh() {
            binding.pickerPath.text = "📂 ${current.absolutePath}"
            val dirs: List<File> = try {
                current.listFiles()
                    ?.filter { it.isDirectory && !it.name.startsWith(".") && !FileUtil.isSymlink(it) }
                    ?.sortedBy { it.name.lowercase() }
                    ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            adapter.clear()
            adapter.addAll(dirs.map { "📁 ${it.name}" })
            binding.pickerEmpty.visibility = if (dirs.isEmpty()) View.VISIBLE else View.GONE
            binding.btnPickerUp.isEnabled = StorageUtil.canGoUp(context, current)
            binding.pickerList.setOnItemClickListener { _, _, position, _ ->
                val d = dirs.getOrNull(position) ?: return@setOnItemClickListener
                current = d
                refresh()
                binding.pickerList.setSelection(0)
            }
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(binding.root)
            .setPositiveButton("이 폴더 선택", null)
            .setNegativeButton("취소", null)
            .create()

        binding.btnPickerUp.setOnClickListener {
            val parent = current.parentFile
            if (parent != null && StorageUtil.canGoUp(context, current)) {
                current = parent
                refresh()
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                onPick(current)
                dialog.dismiss()
            }
            refresh()
        }
        dialog.show()
    }

    private fun normalizeStart(context: Context, start: File): File {
        var p: File? = start
        while (p != null && !p.isDirectory) p = p.parentFile
        if (p == null) p = StorageUtil.primaryRoot()
        if (!StorageUtil.isAllowedDir(context, p)) p = StorageUtil.primaryRoot()
        return p
    }
}
