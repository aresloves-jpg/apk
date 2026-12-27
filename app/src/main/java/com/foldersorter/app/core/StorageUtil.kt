package com.foldersorter.app.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

data class VolumeInfo(
    val label: String,
    val root: File,
    val removable: Boolean
)

/** 휴대폰 저장소·USB 볼륨과 모든 파일 접근 권한 도우미 */
object StorageUtil {
    fun primaryRoot(): File = Environment.getExternalStorageDirectory()

    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Environment.isExternalStorageManager()
            } catch (_: Exception) {
                false
            }
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun openAllFilesSettings(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                context.startActivity(intent)
                return
            }
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        }
    }

    fun volumes(context: Context): List<VolumeInfo> {
        val primary = primaryRoot()
        val out = LinkedHashMap<String, VolumeInfo>()
        out[primary.absolutePath] = VolumeInfo("휴대폰 저장소", primary, false)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                if (sm != null) {
                    for (v in sm.storageVolumes) {
                        val dir = v.directory
                        if (dir != null && dir.isDirectory && dir.absolutePath != primary.absolutePath) {
                            val desc = try {
                                v.getDescription(context)
                            } catch (_: Exception) {
                                dir.name
                            }
                            out[dir.absolutePath] = VolumeInfo(desc.ifBlank { dir.name }, dir, v.isRemovable)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val dirs = context.getExternalFilesDirs(null)
            for (d in dirs) {
                if (d == null) continue
                val p = d.absolutePath
                val idx = p.indexOf("/Android/data/")
                val rootPath = if (idx > 0) p.substring(0, idx) else p
                val root = File(rootPath)
                if (root.isDirectory && root.absolutePath != primary.absolutePath && !out.containsKey(root.absolutePath)) {
                    out[root.absolutePath] = VolumeInfo("외부 저장소 (${root.name})", root, true)
                }
            }
        } catch (_: Exception) {
        }

        try {
            val list = File("/storage").listFiles()
            if (list != null) {
                val re = Regex("""^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$""")
                for (f in list) {
                    if (f.isDirectory && re.matches(f.name) && !out.containsKey(f.absolutePath)) {
                        out[f.absolutePath] = VolumeInfo("USB/외부 저장소 (${f.name})", f, true)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return out.values.toList()
    }

    fun removableVolumes(context: Context): List<VolumeInfo> = volumes(context).filter { it.removable }

    fun isAllowedDir(context: Context, dir: File): Boolean {
        val path = dir.absolutePath
        return volumes(context).any { Names.isWithin(path, it.root.absolutePath) }
    }

    /** 폴더 선택기에서 '상위 폴더'로 올라갈 수 있는지 (허용된 볼륨 루트 위로는 못 감) */
    fun canGoUp(context: Context, dir: File): Boolean {
        val parent = dir.parentFile ?: return false
        if (parent.absolutePath == "/" || parent.absolutePath == "/storage") return false
        return isAllowedDir(context, parent)
    }
}
