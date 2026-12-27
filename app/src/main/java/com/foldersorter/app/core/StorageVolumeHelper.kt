package com.foldersorter.app.core

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java.io.File

/**
 * 안드로이드 11~15+ 에서 외장하드/USB OTG 를 자동으로 찾습니다.
 * 1) StorageManager.storageVolumes (이동식 · 마운트 상태 · 설명)
 * 2) StorageVolume.directory (API 30+) — 스코프 저장소 때문에 못 읽을 수 있어 SAF 를 함께 씀
 * 3) getExternalFilesDirs(null) · /storage/<UUID> 로 누락된 이동식 루트 보완
 * 4) StatFs 로 전체/남은 용량
 * 5) UsbManager.deviceList 로 "꽂혔는데 마운트 안 됨" 진단
 */
object StorageVolumeHelper {
    const val EXTRA_INITIAL_URI = "android.provider.extra.INITIAL_URI"

    private val HIDDEN_STATES = setOf(
        Environment.MEDIA_REMOVED,
        Environment.MEDIA_NOFS,
        Environment.MEDIA_EJECTING,
        "unmountable",
        Environment.MEDIA_CHECKING,
        Environment.MEDIA_UNKNOWN
    )

    fun scan(context: Context): List<StorageDrive> {
        val out = LinkedHashMap<String, StorageDrive>()
        val primaryRoot = try {
            Environment.getExternalStorageDirectory()
        } catch (_: Exception) {
            File(StorageLabels.INTERNAL_ROOT)
        }
        val primaryState = try {
            Environment.getExternalStorageState()
        } catch (_: Exception) {
            Environment.MEDIA_MOUNTED
        }
        val primaryMounted = primaryState == Environment.MEDIA_MOUNTED ||
            primaryState == Environment.MEDIA_MOUNTED_READ_ONLY
        out["primary"] = makeDrive(
            id = "primary",
            volumeId = "primary",
            name = StorageLabels.INTERNAL_NAME,
            root = primaryRoot,
            removable = false,
            isPrimary = true,
            mounted = primaryMounted,
            source = "primary"
        )

        val sm = try {
            context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        } catch (_: Exception) {
            null
        }
        val volumes: List<StorageVolume> = try {
            sm?.storageVolumes ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        // 1) StorageManager.storageVolumes
        for (v in volumes) {
            try {
                if (v.isPrimary) continue
                val state = try { v.state } catch (_: Exception) { Environment.MEDIA_UNKNOWN }
                if (state in HIDDEN_STATES) continue
                val removable = try { v.isRemovable } catch (_: Exception) { true }
                val mounted = state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
                val uuid = try { v.uuid } catch (_: Exception) { null }

                var dir: File? = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    dir = try { v.directory } catch (_: Exception) { null }
                }
                if (dir == null || !dir.exists()) {
                    val cand = if (!uuid.isNullOrBlank() && !uuid.equals("primary", true)) File("/storage/$uuid") else null
                    if (cand != null && cand.exists()) dir = cand
                }

                val volumeId = when {
                    dir != null && dir.name != "emulated" && dir.name != "0" && dir.name != "self" -> dir.name
                    !uuid.isNullOrBlank() && !uuid.equals("primary", true) -> uuid
                    else -> "external"
                }
                val root = dir ?: File("/storage/$volumeId")
                val desc = try { v.getDescription(context) } catch (_: Exception) { null }?.trim().orEmpty()
                val name = desc.ifBlank {
                    if (removable) "${StorageLabels.EXTERNAL_PREFIX} ($volumeId)" else "외부 저장소"
                }
                if (out.values.any { it.volumeId.equals(volumeId, true) || it.rootPath == root.absolutePath }) continue
                val key = "vol:$volumeId"
                out[key] = makeDrive(key, volumeId, name, root, removable, isPrimary = false, mounted = mounted, source = "storage_manager")
            } catch (_: Exception) {
            }
        }

        // 2) getExternalFilesDirs 로 누락된 이동식 루트 보완 (volume.directory 가 null 인 기기)
        try {
            val dirs = context.getExternalFilesDirs(null)
            for (d in dirs) {
                if (d == null) continue
                val p = d.absolutePath
                val idx = p.indexOf("/Android/data/")
                val rootPath = if (idx > 0) p.substring(0, idx) else p
                if (rootPath == primaryRoot.absolutePath) continue
                if (out.values.any { it.rootPath == rootPath }) continue
                val root = File(rootPath)
                val volId = root.name
                if (out.values.any { it.volumeId.equals(volId, true) }) continue
                val mounted = root.exists() && root.canRead()
                if (!mounted) continue
                val key = "ext:$volId"
                out[key] = makeDrive(
                    key, volId, "${StorageLabels.EXTERNAL_PREFIX} ($volId)", root,
                    removable = true, isPrimary = false, mounted = true, source = "external_files_dirs"
                )
            }
        } catch (_: Exception) {
        }

        // 3) /storage/<UUID> 디렉터리에서도 찾기 (API 26~29 또는 directory 가 null 일 때)
        try {
            val list = File("/storage").listFiles()
            if (list != null) {
                val uuidRe = Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$")
                for (f in list) {
                    if (!f.isDirectory) continue
                    if (!uuidRe.matches(f.name)) continue
                    if (out.values.any { it.volumeId.equals(f.name, true) || it.rootPath == f.absolutePath }) continue
                    val vol = try { sm?.getStorageVolume(f) } catch (_: Exception) { null }
                    val state = try { vol?.state } catch (_: Exception) { null }
                    if (state != null && state in HIDDEN_STATES) continue
                    val mounted = when (state) {
                        Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY -> true
                        null -> f.exists()
                        else -> false
                    }
                    val desc = try { vol?.getDescription(context) } catch (_: Exception) { null }?.trim().orEmpty()
                    val name = desc.ifBlank { "${StorageLabels.EXTERNAL_PREFIX} (${f.name})" }
                    val key = "dir:${f.name}"
                    out[key] = makeDrive(key, f.name, name, f, removable = true, isPrimary = false, mounted = mounted, source = "storage_dir")
                }
            }
        } catch (_: Exception) {
        }

        return out.values.toList()
    }

    private fun makeDrive(
        id: String,
        volumeId: String,
        name: String,
        root: File,
        removable: Boolean,
        isPrimary: Boolean,
        mounted: Boolean,
        source: String
    ): StorageDrive {
        val space = if (mounted) volumeSpace(root) else (null to null)
        return StorageDrive(
            id = id,
            volumeId = volumeId,
            name = name,
            rootPath = root.absolutePath,
            removable = removable,
            isPrimary = isPrimary,
            mounted = mounted,
            totalBytes = space.second,
            freeBytes = space.first,
            source = source
        )
    }

    /** (남은 용량, 전체 용량) — StatFs 먼저, 안 되면 File.usableSpace/totalSpace */
    private fun volumeSpace(root: File): Pair<Long?, Long?> {
        try {
            val st = StatFs(root.path)
            val total = try { st.totalBytes } catch (_: Exception) { 0L }
            val free = try { st.availableBytes } catch (_: Exception) { 0L }
            if (total > 0L) return free to total
        } catch (_: Exception) {
        }
        try {
            val f = StorageMath.nearestExisting(root) ?: root
            if (f.exists()) {
                val total = try { f.totalSpace } catch (_: Exception) { 0L }
                val free = try { f.usableSpace } catch (_: Exception) { 0L }
                if (total > 0L) return free to total
            }
        } catch (_: Exception) {
        }
        return null to null
    }

    /** UsbManager 로 물리 USB 장치 목록을 읽습니다 (마운트 여부와 무관한 진단용) */
    fun usbDevices(context: Context): List<UsbDeviceSummary> {
        val list = ArrayList<UsbDeviceSummary>()
        try {
            val um = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
            for (d in um.deviceList.values) {
                val classes = ArrayList<Int>()
                try {
                    for (i in 0 until d.interfaceCount) {
                        classes.add(d.getInterface(i).interfaceClass)
                    }
                } catch (_: Exception) {
                }
                list.add(
                    UsbDeviceSummary(
                        deviceName = try { d.deviceName } catch (_: Exception) { "" },
                        vendorId = try { d.vendorId } catch (_: Exception) { 0 },
                        productId = try { d.productId } catch (_: Exception) { 0 },
                        deviceClass = try { d.deviceClass } catch (_: Exception) { 0 },
                        interfaceClasses = classes
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun findVolume(sm: StorageManager?, drive: StorageDrive): StorageVolume? {
        if (sm == null) return null
        return try {
            sm.storageVolumes.firstOrNull { v ->
                if (drive.isPrimary) {
                    v.isPrimary
                } else {
                    val uuid = try { v.uuid } catch (_: Exception) { null }
                    val dirName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        try { v.directory?.name } catch (_: Exception) { null }
                    } else null
                    (uuid != null && uuid.equals(drive.volumeId, true)) ||
                        (dirName != null && dirName.equals(drive.volumeId, true))
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * SAF 폴더 선택기 Intent.
     * - drive 가 있으면 API 29+ 에서 volume.createOpenDocumentTreeIntent() 로 그 볼륨에 딱 맞춰 엽니다.
     * - 안 되면 ACTION_OPEN_DOCUMENT_TREE + EXTRA_INITIAL_URI(볼륨 루트) 로 폴백.
     * - drive 가 null 이면 일반 "폴더 직접 선택".
     */
    fun openTreeIntent(context: Context, drive: StorageDrive?): Intent {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        if (drive != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                    val vol = findVolume(sm, drive)
                    if (vol != null) {
                        val intent = vol.createOpenDocumentTreeIntent()
                        intent.addFlags(flags)
                        return intent
                    }
                } catch (_: Exception) {
                }
            }
            val fallback = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            fallback.addFlags(flags)
            try {
                fallback.putExtra(
                    EXTRA_INITIAL_URI,
                    DocumentsContract.buildRootUri(TreeUriInfo.EXTERNALSTORAGE_AUTHORITY, drive.volumeId)
                )
            } catch (_: Exception) {
            }
            return fallback
        }
        val generic = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        generic.addFlags(flags)
        return generic
    }
}
