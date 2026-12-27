package com.foldersorter.app.core

import java.io.File
import java.net.URLDecoder

/** 감지된 저장소 하나 (내장 저장공간 · SD카드 · USB 외장하드) */
data class StorageDrive(
    val id: String,
    val volumeId: String,          // "primary" 또는 이동식 볼륨 UUID (예: "1A2B-3C4D")
    val name: String,              // "내장 저장공간" / "USB 드라이브" 등
    val rootPath: String?,         // "/storage/emulated/0" 또는 "/storage/1A2B-3C4D"
    val removable: Boolean,
    val isPrimary: Boolean,
    val mounted: Boolean,
    val totalBytes: Long?,
    val freeBytes: Long?,
    val source: String = "storage_manager"
)

/** UsbManager 로 본 USB 장치 요약 (외장하드 인식 진단용) */
data class UsbDeviceSummary(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int,
    val interfaceClasses: List<Int>
) {
    val isMassStorage: Boolean get() = UsbDiagnostics.isMassStorage(interfaceClasses, deviceClass)
}

/** 외장하드 인식 진단 결과 */
data class StorageDiagnosis(
    val level: String,             // "ok" | "usb_not_mounted" | "not_found"
    val title: String,
    val message: String,
    val checks: List<String>,
    val usbSummary: String,
    val usbDeviceCount: Int,
    val massStorageCount: Int,
    val mountedExternalCount: Int
)

/** 저장 위치 선택 값 (원래 폴더별 정리 / 일반 폴더 / SAF 트리) */
data class DestinationChoice(
    val kind: String,             // "inplace" | "file" | "saf"
    val path: String? = null,     // kind == file
    val treeUri: String? = null,  // kind == saf
    val subDir: String? = null,   // kind == saf 하위 폴더 (예: "정리됨")
    val label: String,            // 화면에 보여 줄 한국어 이름 (content:// 원문 금지)
    val preset: String? = null    // "inplace" | "organized" | "usb_pending" | "ext_root" | "ext_organized" | "custom"
)

/** 저장소 이름 · 남은 용량 · 상태를 초보자도 읽기 쉬운 한국어로 만듭니다. */
object StorageLabels {
    const val INTERNAL_NAME = "내장 저장공간"
    const val EXTERNAL_PREFIX = "외장하드"
    const val INTERNAL_ROOT = "/storage/emulated/0"

    fun capacityText(freeBytes: Long?, totalBytes: Long?): String = when {
        freeBytes != null && totalBytes != null ->
            "남은 공간 ${Formatting.formatSize(freeBytes)} / ${Formatting.formatSize(totalBytes)}"
        freeBytes != null -> "남은 공간 ${Formatting.formatSize(freeBytes)}"
        totalBytes != null -> "전체 ${Formatting.formatSize(totalBytes)} · 남은 공간 확인 불가"
        else -> "남은 공간 확인 불가"
    }

    fun statusBadge(mounted: Boolean, hasPermission: Boolean): String = when {
        !mounted -> "연결 안 됨"
        hasPermission -> "바로 사용 가능"
        else -> "터치해 권한 연결"
    }

    fun driveTitle(drive: StorageDrive): String =
        if (drive.isPrimary) "📱 $INTERNAL_NAME" else "🔌 ${drive.name}"

    fun driveSubLine(drive: StorageDrive, hasSafPermission: Boolean): String =
        "${capacityText(drive.freeBytes, drive.totalBytes)} · ${statusBadge(drive.mounted, hasSafPermission || drive.isPrimary)}"

    /** /storage/emulated/0/Movies/USB백업대기 → "내장 저장공간 › Movies/USB백업대기" */
    fun filePathLabel(path: String, drives: List<StorageDrive> = emptyList()): String {
        val p = path.trimEnd('/')
        if (p.isEmpty()) return path
        if (p == INTERNAL_ROOT) return INTERNAL_NAME
        if (p.startsWith("$INTERNAL_ROOT/")) return "$INTERNAL_NAME › ${p.removePrefix("$INTERNAL_ROOT/")}"
        for (d in drives) {
            val root = d.rootPath?.trimEnd('/') ?: continue
            if (root == INTERNAL_ROOT || root.isEmpty()) continue
            if (p == root) return d.name
            if (p.startsWith("$root/")) return "${d.name} › ${p.removePrefix("$root/")}"
        }
        if (p.startsWith("/storage/")) {
            val rest = p.removePrefix("/storage/")
            val seg = rest.substringBefore('/')
            val rel = rest.substringAfter('/', "")
            val name = "$EXTERNAL_PREFIX ($seg)"
            return if (rel.isEmpty()) name else "$name › $rel"
        }
        val last = p.substringAfterLast('/')
        return if (last.isBlank()) p else "폴더 › $last"
    }

    /** SAF 트리 URI → "USB 드라이브 › 정리됨" (content:// 같은 주소는 절대 보여 주지 않음) */
    fun safLabel(
        treeUri: String,
        subDir: String? = null,
        drives: List<StorageDrive> = emptyList()
    ): String {
        val base = TreeUriInfo.friendlyLabel(treeUri, drives)
        val sub = subDir?.trim('/')?.takeIf { it.isNotEmpty() }
        return if (sub == null) base else "$base › $sub"
    }

    /** SAF 상대 폴더 두 개를 안전하게 이어 붙입니다. ("정리됨" + "영상/2026-07" → "정리됨/영상/2026-07") */
    fun joinRelDir(subDir: String?, relDir: String?): String {
        val a = subDir?.trim('/')?.takeIf { it.isNotEmpty() }
        val b = relDir?.trim('/')?.takeIf { it.isNotEmpty() }
        return listOfNotNull(a, b).joinToString("/")
    }
}

/** SAF tree URI 문자열 해석 (android.net.Uri 없이 순수 문자열로 처리) */
object TreeUriInfo {
    const val EXTERNALSTORAGE_AUTHORITY = "com.android.externalstorage.documents"

    data class Parsed(
        val authority: String,
        val volumeId: String?,
        val relPath: String,
        val documentId: String
    )

    fun decode(value: String): String = try {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        value
    }

    fun isTreeUri(value: String?): Boolean =
        !value.isNullOrBlank() && value.startsWith("content://") && value.contains("/tree/")

    fun parse(treeUri: String?): Parsed? {
        if (treeUri.isNullOrBlank()) return null
        val noScheme = treeUri.substringAfter("://", treeUri)
        val authority = noScheme.substringBefore('/')
        val afterTree = treeUri.substringAfter("/tree/", "")
        if (afterTree.isEmpty()) return null
        val docIdRaw = afterTree.substringBefore('/').substringBefore('?')
        val docId = decode(docIdRaw)
        val volumeId: String?
        val rel: String
        if (docId.contains(':')) {
            volumeId = docId.substringBefore(':').trim().takeIf { it.isNotEmpty() }
            rel = docId.substringAfter(':').trim('/')
        } else {
            volumeId = null
            rel = ""
        }
        return Parsed(authority, volumeId, rel, docId)
    }

    fun volumeIdOf(treeUri: String?): String? = parse(treeUri)?.volumeId

    /** 외장하드/USB 볼륨의 트리인지 (primary·내장이 아닌지) */
    fun isExternalTree(treeUri: String?): Boolean {
        val p = parse(treeUri) ?: return false
        if (p.authority != EXTERNALSTORAGE_AUTHORITY) return false
        val vol = p.volumeId ?: return false
        return !vol.equals("primary", true) && !vol.equals("home", true)
    }

    /** 트리 루트가 외장하드인지 내장인지 판별할 때 쓰는 볼륨 id (내장은 "primary") */
    fun normalizedVolumeId(treeUri: String?): String? {
        val p = parse(treeUri) ?: return null
        if (p.authority != EXTERNALSTORAGE_AUTHORITY) return null
        val vol = p.volumeId ?: return null
        return if (vol.equals("home", true)) "primary" else vol
    }

    fun friendlyLabel(treeUri: String, drives: List<StorageDrive> = emptyList()): String {
        val p = parse(treeUri) ?: return "저장 위치"
        val vol = p.volumeId
        val base = when {
            p.authority.isNotEmpty() && p.authority != EXTERNALSTORAGE_AUTHORITY ->
                if (p.authority.contains("downloads", true)) "다운로드 폴더" else "저장 위치"
            vol == null || vol.equals("primary", true) || vol.equals("home", true) -> StorageLabels.INTERNAL_NAME
            else -> drives.firstOrNull { !it.isPrimary && it.volumeId.equals(vol, true) }?.name
                ?: "${StorageLabels.EXTERNAL_PREFIX} ($vol)"
        }
        val rel = p.relPath.trim('/')
        return if (rel.isEmpty()) base else "$base › $rel"
    }
}

/** 외장하드/USB 인식 진단 — NTFS·전원·OTG 3가지 확인 안내 */
object UsbDiagnostics {
    const val USB_CLASS_MASS_STORAGE = 8
    const val LEVEL_OK = "ok"
    const val LEVEL_USB_NOT_MOUNTED = "usb_not_mounted"
    const val LEVEL_NOT_FOUND = "not_found"

    const val CHECK_FILESYSTEM =
        "파일 형식 — 안드로이드는 exFAT·FAT32를 바로 읽어요. NTFS 외장하드는 '내 파일' 앱에도 안 보일 수 있으니, PC에서 데이터를 백업한 뒤 exFAT로 포맷하세요."
    const val CHECK_POWER =
        "전원 부족 — 2.5형·3.5형 외장하드는 휴대폰 전원만으로 부족할 수 있어요. 보조 전원(전원 어댑터)이 있는 USB 허브·멀티허브에 꽂아 보세요."
    const val CHECK_CABLE =
        "OTG 케이블 — C타입 OTG 젠더나 멀티허브를 끼웠는지 확인하고, 꽂은 뒤 [외장하드 다시 찾기]를 눌러 주세요."

    val DEFAULT_CHECKS: List<String> = listOf(CHECK_FILESYSTEM, CHECK_POWER, CHECK_CABLE)

    fun isMassStorage(interfaceClasses: List<Int>, deviceClass: Int = 0): Boolean =
        deviceClass == USB_CLASS_MASS_STORAGE || interfaceClasses.any { it == USB_CLASS_MASS_STORAGE }

    fun usbSummaryLine(devices: List<UsbDeviceSummary>): String {
        if (devices.isEmpty()) return "USB 장치 없음"
        val mass = devices.count { it.isMassStorage }
        return when {
            mass == 0 -> "USB 장치 ${devices.size}개 감지 · 저장장치(외장하드) 없음"
            mass == devices.size -> "USB 장치 ${devices.size}개 감지 · 저장장치(외장하드) ${mass}개"
            else -> "USB 장치 ${devices.size}개 감지 · 그중 저장장치(외장하드) ${mass}개"
        }
    }

    fun diagnose(drives: List<StorageDrive>, usbDevices: List<UsbDeviceSummary>): StorageDiagnosis {
        val mountedExternal = drives.filter { it.removable && it.mounted }
        val unmountedExternal = drives.filter { it.removable && !it.mounted }
        val mass = usbDevices.filter { it.isMassStorage }
        val summary = usbSummaryLine(usbDevices)
        return when {
            mountedExternal.isNotEmpty() -> StorageDiagnosis(
                level = LEVEL_OK,
                title = "외장 저장소 ${mountedExternal.size}개가 연결됐어요",
                message = "목록에서 외장하드를 터치해 권한을 연결하면 저장 위치로 바로 고를 수 있어요. 한 번 연결하면 다음부터는 기억해요.",
                checks = emptyList(),
                usbSummary = summary,
                usbDeviceCount = usbDevices.size,
                massStorageCount = mass.size,
                mountedExternalCount = mountedExternal.size
            )
            mass.isNotEmpty() || unmountedExternal.isNotEmpty() -> StorageDiagnosis(
                level = LEVEL_USB_NOT_MOUNTED,
                title = "USB가 꽂혔지만 외장하드로 보이지 않아요",
                message = if (mass.isNotEmpty())
                    "USB 저장장치(외장하드)가 연결된 것은 감지됐는데, 휴대폰이 저장소로 열지 못했어요. 아래 3가지를 확인해 주세요."
                else
                    "외장 저장소가 연결은 됐는데 아직 사용할 수 없는 상태예요. 아래 3가지를 확인해 주세요.",
                checks = DEFAULT_CHECKS,
                usbSummary = summary,
                usbDeviceCount = usbDevices.size,
                massStorageCount = mass.size,
                mountedExternalCount = 0
            )
            else -> StorageDiagnosis(
                level = LEVEL_NOT_FOUND,
                title = "외장하드·USB를 찾지 못했어요",
                message = "외장하드를 꽂은 뒤 [외장하드 다시 찾기]를 눌러 주세요. 꽂았는데도 안 보이면 아래 3가지를 확인해 주세요.",
                checks = DEFAULT_CHECKS,
                usbSummary = summary,
                usbDeviceCount = usbDevices.size,
                massStorageCount = 0,
                mountedExternalCount = 0
            )
        }
    }
}

/** 저장 위치 선택 값 만들기 + 비교 */
object Destinations {
    const val KIND_INPLACE = "inplace"
    const val KIND_FILE = "file"
    const val KIND_SAF = "saf"

    const val PRESET_INPLACE = "inplace"
    const val PRESET_ORGANIZED = "organized"
    const val PRESET_USB_PENDING = "usb_pending"
    const val PRESET_EXT_ROOT = "ext_root"
    const val PRESET_EXT_ORGANIZED = "ext_organized"
    const val PRESET_CUSTOM = "custom"

    const val ORGANIZED_DIR = "정리됨"
    const val USB_PENDING_DIR = "USB백업대기"
    const val OLD_SCREENSHOT_DIR = "오래된캡처"

    fun inPlace(label: String = "원래 폴더별로 정리 (기본)"): DestinationChoice =
        DestinationChoice(KIND_INPLACE, label = label, preset = PRESET_INPLACE)

    fun file(
        path: String,
        preset: String? = null,
        drives: List<StorageDrive> = emptyList()
    ): DestinationChoice =
        DestinationChoice(
            kind = KIND_FILE,
            path = path,
            label = StorageLabels.filePathLabel(path, drives),
            preset = preset
        )

    fun saf(
        treeUri: String,
        subDir: String? = null,
        preset: String? = null,
        drives: List<StorageDrive> = emptyList()
    ): DestinationChoice {
        val sub = subDir?.trim('/')?.takeIf { it.isNotEmpty() }
        return DestinationChoice(
            kind = KIND_SAF,
            treeUri = treeUri,
            subDir = sub,
            label = StorageLabels.safLabel(treeUri, sub, drives),
            preset = preset
        )
    }

    /** 미리보기·안내 문구에 쓰는 기준 라벨 (제자리 정리면 "원래 폴더 안") */
    fun previewBaseLabel(choice: DestinationChoice?): String = when {
        choice == null -> ""
        choice.kind == KIND_INPLACE -> "원래 폴더 안"
        else -> choice.label
    }

    /** "만들 폴더 이름"까지 반영한 실제 저장 위치 라벨 (예: "USB 드라이브 › 정리됨 › 2026_정리") */
    fun effectiveLabel(choice: DestinationChoice?, customName: String?): String {
        if (choice == null) return "저장 위치"
        val name = sanitizeFolderName(customName)
        if (name.isEmpty()) return choice.label
        return when (choice.kind) {
            KIND_INPLACE -> "원래 폴더 안 › $name"
            else -> "${choice.label} › $name"
        }
    }

    /** "만들 폴더 이름"까지 반영한 실제 File 목적지 (폴더가 없으면 아직 존재하지 않는 File) */
    fun effectiveFilePath(choice: DestinationChoice?, customName: String?): File? {
        if (choice == null || choice.kind != KIND_FILE) return null
        val base = filePathOf(choice) ?: return null
        val name = sanitizeFolderName(customName)
        return if (name.isEmpty()) base else File(base, name)
    }

    /** "만들 폴더 이름"까지 합친 SAF 목적지 하위 폴더 (예: "정리됨/2026_정리") */
    fun effectiveSafSubDir(choice: DestinationChoice?, customName: String?): String? {
        if (choice == null || choice.kind != KIND_SAF) return null
        val name = sanitizeFolderName(customName)
        val combined = StorageLabels.joinRelDir(choice.subDir, name)
        return combined.takeIf { it.isNotEmpty() }
    }

    fun same(a: DestinationChoice?, b: DestinationChoice?): Boolean {
        if (a == null || b == null) return false
        return a.kind == b.kind &&
            a.path == b.path &&
            a.treeUri == b.treeUri &&
            (a.subDir ?: "") == (b.subDir ?: "")
    }

    /** 파일 경로가 저장 위치(폴더) 안인지 — 원본 폴더 안에 저장하는 것 방지 등 */
    fun filePathOf(choice: DestinationChoice?): File? =
        if (choice != null && choice.kind == KIND_FILE && !choice.path.isNullOrBlank()) File(choice.path) else null

    /**
     * 사용자가 한 번 허용해 둔 외장하드마다 [외장하드 루트] · [외장하드 › 정리됨] 빠른 선택을 만듭니다.
     * 권한이 살아 있는(persisted) 트리만, 외장하드 볼륨만 대상으로 합니다.
     */
    fun externalPresets(
        drives: List<StorageDrive>,
        saved: List<SavedTreeRef>,
        persisted: Set<String>
    ): List<Pair<String, DestinationChoice>> {
        val out = ArrayList<Pair<String, DestinationChoice>>()
        for (t in saved) {
            if (!TreeUriInfo.isExternalTree(t.uri)) continue
            if (t.uri !in persisted) continue
            val vol = t.volumeId ?: continue
            val driveName = drives.firstOrNull { !it.isPrimary && it.volumeId.equals(vol, true) }?.name
                ?: "${StorageLabels.EXTERNAL_PREFIX} ($vol)"
            out.add("$driveName 루트" to saf(t.uri, null, PRESET_EXT_ROOT, drives))
            out.add("$driveName › $ORGANIZED_DIR" to saf(t.uri, ORGANIZED_DIR, PRESET_EXT_ORGANIZED, drives))
        }
        return out
    }
}

/** SAF 로 기억해 둔 트리를 순수 로직에서 쓰기 위한 요약 (SafPrefs.SavedTree 와 같은 정보) */
data class SavedTreeRef(val uri: String, val volumeId: String?)
