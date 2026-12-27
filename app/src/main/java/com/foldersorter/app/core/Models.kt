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
    val destRootPath: String? = null
) {
    /** 외장하드(SAF)로 복사+검증하는 모드인지 */
    val isSafDest: Boolean get() = destTreeUri != null
    /** 원래 폴더별로 정리(제자리 정리)인지 */
    val isInPlace: Boolean get() = destTreeUri == null && destRootPath == null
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
