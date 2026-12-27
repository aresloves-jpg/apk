package com.foldersorter.app.core

/** 미디어 파일 하나 (File 기반 또는 SAF 기반) */
data class MediaFile(
    val sourcePath: String?,
    val sourceUri: String?,
    val displayPath: String,
    val origName: String,
    val destName: String,
    val size: Long,
    val mtimeMs: Long,
    val group: String,
    val kind: String,          // "영상" | "사진"
    val location: String,
    val sourceLabel: String,
    val previewName: String = destName
)

/** 영상·사진 정리 설정 */
data class VideoOptions(
    val sourceMode: String,        // "phone" | "root_file" | "root_saf"
    val sourceRoot: String?,       // 절대 경로 또는 SAF tree URI 문자열
    val sourceRootName: String?,
    val destPath: String?,         // File 목적지 (SAF 목적지면 null)
    val destTreeUri: String?,      // SAF 목적지 tree URI (File 목적지면 null)
    val destLabel: String,
    val groupBy: String,
    val minMb: Int,
    val includeVideos: Boolean,
    val includePhotos: Boolean,
    val prefixLocation: Boolean,
    val removeEmptyDirs: Boolean,
    val transferMode: String,      // "move" | "copy"
    val deleteOriginal: Boolean,
    val destSubDir: String? = null // SAF 목적지 하위 폴더 (예: "정리됨")
)

data class GroupInfo(
    val group: String,
    val kind: String,
    val sub: String,
    val count: Int,
    val bytes: Long,
    val samples: List<String>
)

data class Fat32File(
    val name: String,
    val displayPath: String,
    val size: Long
)

data class ScanResult(
    val ok: Boolean,
    val error: String? = null,
    val files: List<MediaFile> = emptyList(),
    val skippedSmall: Int = 0,
    val skippedKind: Int = 0,
    val missingSources: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val groups: List<GroupInfo> = emptyList(),
    val fat32Files: List<Fat32File> = emptyList(),
    val emptyDirs: List<String> = emptyList(),
    val totalBytes: Long = 0,
    val totalVideos: Int = 0,
    val totalPhotos: Int = 0,
    val sourceLabel: String = "",
    val sourceBasePath: String? = null,
    val sameDevice: Boolean? = null,
    val destFree: Long? = null,
    val fits: Boolean? = null,
    val cleanupRoots: List<String> = emptyList(),
    val supportsEmptyCleanup: Boolean = false,
    val skippableReasons: Map<String, Int> = emptyMap()
) {
    val totalCount: Int get() = files.size
    val fat32Count: Int get() = fat32Files.size
}

/** Tab 1 에서 직접 추가한 정리 대상(원본) 폴더 하나 — 일반 File 경로 또는 SAF 트리 */
data class CustomSourceFolder(
    val key: String,          // "file:<절대경로>" | "saf:<treeUri>"
    val sourceKind: String,   // "file" | "saf"
    val location: String,     // 절대 경로 또는 SAF tree URI 문자열
    val label: String         // 화면용 한국어 라벨 (예: "내장 저장공간 › DCIM/Camera")
)

/** 직접 추가한 대상 폴더 만들기 · 키 규칙 (순수 Kotlin) */
object CustomSources {
    const val KIND_FILE = "file"
    const val KIND_SAF = "saf"

    fun keyOf(kind: String, location: String): String =
        if (kind == KIND_SAF) "saf:${location.trim()}"
        else "file:${java.io.File(location).absoluteFile.normalize().path}"

    fun fileSource(dir: java.io.File, drives: List<StorageDrive> = emptyList()): CustomSourceFolder {
        val path = dir.absoluteFile.normalize().path
        return CustomSourceFolder(
            key = keyOf(KIND_FILE, path),
            sourceKind = KIND_FILE,
            location = path,
            label = StorageLabels.filePathLabel(path, drives)
        )
    }

    fun safSource(treeUri: String, drives: List<StorageDrive> = emptyList()): CustomSourceFolder =
        CustomSourceFolder(
            key = keyOf(KIND_SAF, treeUri),
            sourceKind = KIND_SAF,
            location = treeUri.trim(),
            label = TreeUriInfo.friendlyLabel(treeUri.trim(), drives)
        )
}

/** 폴더 정리 미리보기 결과 */
data class SortMove(
    val src: String,
    val dst: String,
    val target: String,
    val category: String,
    val size: Long,
    val mtimeNs: Long
)

data class SortTargetResult(
    val key: String,
    val label: String,
    val uiLabel: String,
    val exists: Boolean,
    val unreadable: Boolean,
    val moves: List<SortMove>,
    val skipped: Map<String, Int>,
    val errors: List<String>,
    val stayCount: Int
)

data class SortPreview(
    val ok: Boolean,
    val error: String? = null,
    val results: List<SortTargetResult> = emptyList(),
    val totalMoves: Int = 0,
    val totalBytes: Long = 0,
    val skippedTotal: Int = 0,
    val destTreeUri: String? = null,
    val destLabel: String? = null,
    val destRootPath: String? = null,
    val destSubDir: String? = null,        // SAF 목적지 하위 폴더 (정리됨/만들 폴더 이름)
    val customFolderName: String? = null,  // 다듬은 "만들 폴더 이름" (비어 있으면 null)
    val hasSafSource: Boolean = false,     // 직접 추가한 SAF 대상 폴더가 하나라도 있는지
    val safDestTrees: Map<String, String> = emptyMap() // target.key -> SAF 목적지 tree URI
) {
    /** 외장하드(SAF)로 복사+검증하는 모드인지 */
    val isSafDest: Boolean get() = destTreeUri != null
    /** 원래 폴더별로 정리(제자리 정리)인지 */
    val isInPlace: Boolean get() = destTreeUri == null && destRootPath == null && !hasSafSource
    /** 복사+SHA-256 검증(SAF) 실행 경로를 타는지 (SAF 목적지 또는 SAF 대상 폴더 포함) */
    val usesSafCopy: Boolean get() = destTreeUri != null || hasSafSource
}

/** 선택 복사에서 펼친 파일 하나 */
data class SelectiveSourceFile(
    val sourceFile: java.io.File?,
    val sourceUri: String?,
    val relPath: String,      // 원본 루트 기준 상대 경로 (예: "영상/2026-07/a.mp4")
    val name: String,
    val size: Long,
    val mtimeMs: Long,
    val kind: String          // "영상" | "사진" | "파일"
)

/** 선택 복사에 체크한 항목 하나 (폴더면 펼쳐서 복사) */
data class SelectedEntry(
    val key: String,
    val name: String,
    val relPath: String,
    val isDir: Boolean,
    val size: Long,
    val count: Int,
    val isSaf: Boolean = false
)
