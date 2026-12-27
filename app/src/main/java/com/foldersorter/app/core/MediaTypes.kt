package com.foldersorter.app.core

/** 파일 종류(확장자) 규칙 — sorter_app.py 와 동일한 목록 */
object MediaTypes {
    val CATEGORY_EXTENSIONS: Map<String, List<String>> = linkedMapOf(
        "문서" to listOf(
            ".pdf", ".hwp", ".hwpx", ".doc", ".docx", ".xls", ".xlsx",
            ".ppt", ".pptx", ".txt", ".csv", ".md"
        ),
        "사진" to listOf(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif",
            ".bmp", ".dng", ".raw"
        ),
        "영상" to listOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".3gp", ".wmv"),
        "음악" to listOf(".mp3", ".wav", ".flac", ".m4a", ".aac", ".ogg", ".opus"),
        "압축" to listOf(".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz"),
        "설치파일" to listOf(".apk", ".xapk", ".apkm", ".aab"),
        "기타" to emptyList()
    )

    val CATEGORY_ORDER: List<String> = listOf("문서", "사진", "영상", "음악", "압축", "설치파일", "기타")
    val KAKAO_CATEGORIES: List<String> = listOf("문서", "사진", "영상", "음악", "압축", "기타")

    val INCOMPLETE_SUFFIXES: List<String> = listOf(".crdownload", ".part", ".tmp", ".pending", ".download")
    val MEDIA_INCOMPLETE_SUFFIXES: List<String> = INCOMPLETE_SUFFIXES + ".copying"

    val VIDEO_EXTENSIONS: Set<String> = setOf(
        ".mp4", ".mkv", ".avi", ".mov", ".webm",
        ".3gp", ".wmv", ".mts", ".m2ts", ".flv"
    )
    val PHOTO_EXTENSIONS: Set<String> = setOf(
        ".jpg", ".jpeg", ".png", ".webp", ".gif",
        ".heic", ".heif", ".bmp", ".dng", ".raw"
    )

    const val VIDEO_KIND = "영상"
    const val PHOTO_KIND = "사진"

    val VIDEO_SOURCES: List<String> = listOf("DCIM", "Movies", "Download", "Pictures")

    private val EXT_TO_CATEGORY: Map<String, String> = buildMap {
        for ((cat, exts) in CATEGORY_EXTENSIONS) {
            for (ext in exts) put(ext.lowercase(), cat)
        }
    }

    /** 마지막 '.' 이후 확장자 (소문자). 점으로 시작하는 숨김 파일은 확장자 없음. */
    fun extensionOf(name: String): String {
        val i = name.lastIndexOf('.')
        if (i <= 0) return ""
        return name.substring(i).lowercase()
    }

    fun classify(fileName: String, allowedCategories: List<String>? = null): String {
        val suffix = extensionOf(fileName)
        var category = if (suffix.isNotEmpty()) EXT_TO_CATEGORY[suffix] ?: "기타" else "기타"
        if (allowedCategories != null && category !in allowedCategories) category = "기타"
        return category
    }

    fun isIncomplete(name: String, suffixes: List<String> = INCOMPLETE_SUFFIXES): Boolean {
        val lower = name.lowercase()
        return suffixes.any { lower.endsWith(it) }
    }

    /** 영상·사진 종류. 해당 없으면 null */
    fun mediaKind(name: String): String? {
        val ext = extensionOf(name)
        return when {
            ext in VIDEO_EXTENSIONS -> VIDEO_KIND
            ext in PHOTO_EXTENSIONS -> PHOTO_KIND
            else -> null
        }
    }

    fun mediaKindForExtension(ext: String): String? {
        val e = ext.lowercase()
        return when {
            e in VIDEO_EXTENSIONS -> VIDEO_KIND
            e in PHOTO_EXTENSIONS -> PHOTO_KIND
            else -> null
        }
    }

    /** 선택 복사용 종류: 영상/사진/파일 */
    fun selectiveKind(name: String): String = mediaKind(name) ?: "파일"
}
