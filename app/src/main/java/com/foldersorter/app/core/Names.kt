package com.foldersorter.app.core

import java.io.File

/** 폴더·파일 이름 정리 규칙 — sorter_app.py 와 동일 */
object Names {
    const val LOCATION_LABEL_MAX_LEN = 80

    private val INVALID_NAME_CHARS_RE = Regex("""[<>:"/\\|?*\x00-\x1f]""")
    private val WHITESPACE_RE = Regex("""\s+""")
    private val ORGANIZED_LEAD_RE = Regex("""^(?:(?:영상|사진)|\d{4}-\d{2})[_ ]+""")
    private val ORGANIZED_MONTH_ONLY_RE = Regex("""^\d{4}-\d{2}$""")

    fun safeGroupName(name: String?): String {
        var n = INVALID_NAME_CHARS_RE.replace(name ?: "", "_")
        n = n.trim()
        n = WHITESPACE_RE.replace(n, " ")
        n = n.trimEnd { it == ' ' || it == '.' }
        if (n.isEmpty() || n == "." || n == "..") return "기타"
        return n
    }

    /** 파일 이름을 [stem, suffix] 로 나눕니다. os.path.splitext 와 같은 규칙. */
    fun splitExt(name: String): Pair<String, String> {
        val i = name.lastIndexOf('.')
        if (i <= 0) return name to ""
        return name.substring(0, i) to name.substring(i)
    }

    /** baseDir 기준 상대 경로 (구분자 '/' ). 범위 밖이면 null */
    fun relativePath(fullPath: String, baseDir: String): String? {
        return try {
            val f = File(fullPath).absoluteFile.normalize()
            val b = File(baseDir).absoluteFile.normalize()
            val rel = f.relativeTo(b).path.replace('\\', '/')
            if (rel == ".") "" else rel
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * 기준 폴더(baseDir) 기준 상대 경로에서 '위치 이름'을 만듭니다.
     *  DCIM/DJI Album/abc.mp4        -> DJI Album
     *  DCIM/여행/제주/a.mp4          -> 여행_제주
     *  DCIM/abc.mp4                  -> DCIM
     */
    fun buildLocationLabel(
        fullPath: String,
        baseDir: String,
        sourceLabel: String,
        maxLen: Int = LOCATION_LABEL_MAX_LEN
    ): String {
        val rel = relativePath(fullPath, baseDir) ?: return safeGroupName(sourceLabel)
        val parts = rel.split('/').filter { it.isNotEmpty() && it != "." }
        val folders = if (parts.isEmpty()) emptyList() else parts.dropLast(1)
        val chosen: List<String> = when {
            folders.isEmpty() -> listOf(sourceLabel)
            folders.size > 1 -> folders.drop(1)      // 최상위(DCIM 등)는 빼고 하위 폴더 경로
            else -> folders
        }
        var label = safeGroupName(chosen.joinToString("_") { safeGroupName(it) })
        if (label.length > maxLen) {
            label = label.take(maxLen).trimEnd { it == ' ' || it == '.' }
            if (label.isEmpty()) label = "기타"
        }
        return label
    }

    /**
     * 직접 지정한 폴더(rootDir) 기준 위치 이름.
     *  root/여행/제주/a.mp4   -> 여행_제주
     *  root/DCIM/Camera/a.jpg -> DCIM_Camera
     *  root/a.mp4             -> root 폴더 이름
     */
    fun buildLocationLabelFromRoot(
        fullPath: String,
        rootDir: String,
        maxLen: Int = LOCATION_LABEL_MAX_LEN
    ): String {
        val rel = relativePath(fullPath, rootDir)
        val folders: List<String> = if (rel == null) {
            emptyList()
        } else {
            val parts = rel.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty()) emptyList() else parts.dropLast(1)
        }
        var label = if (folders.isNotEmpty()) {
            safeGroupName(folders.joinToString("_") { safeGroupName(it) })
        } else {
            safeGroupName(File(rootDir).name.ifEmpty { "루트" })
        }
        if (label.length > maxLen) {
            label = label.take(maxLen).trimEnd { it == ' ' || it == '.' }
            if (label.isEmpty()) label = "기타"
        }
        return label
    }

    /** SAF 상대 폴더 목록으로 위치 이름 만들기 (rootName 포함 규칙은 buildLocationLabelFromRoot 와 같음) */
    fun locationLabelFromParts(
        folderParts: List<String>,
        rootName: String,
        maxLen: Int = LOCATION_LABEL_MAX_LEN
    ): String {
        var label = if (folderParts.isNotEmpty()) {
            safeGroupName(folderParts.joinToString("_") { safeGroupName(it) })
        } else {
            safeGroupName(rootName.ifEmpty { "루트" })
        }
        if (label.length > maxLen) {
            label = label.take(maxLen).trimEnd { it == ' ' || it == '.' }
            if (label.isEmpty()) label = "기타"
        }
        return label
    }

    /**
     * 이미 정리해 둔 폴더 이름(예: '사진/2026-04_Camera')에서 앞에 붙은
     * '영상_', '사진_', 'YYYY-MM_' 을 떼고 위치 이름만 뽑습니다.
     */
    fun cleanLocationLabel(locationLabel: String?): String {
        if (locationLabel.isNullOrBlank()) return ""
        var label = safeGroupName(locationLabel)
        while (true) {
            if (label == MediaTypes.VIDEO_KIND || label == MediaTypes.PHOTO_KIND ||
                ORGANIZED_MONTH_ONLY_RE.matches(label)
            ) {
                return ""
            }
            val m = ORGANIZED_LEAD_RE.find(label) ?: break
            if (m.range.first != 0) break
            label = label.substring(m.range.last + 1).trim()
        }
        label = label.trim { it == ' ' || it == '_' }
        if (label.isEmpty() || label == MediaTypes.VIDEO_KIND || label == MediaTypes.PHOTO_KIND) return ""
        return label
    }

    /** 파일명 앞에 위치를 붙입니다. 이미 붙어 있으면 두 번 붙이지 않음. */
    fun applyLocationPrefix(name: String, locationLabel: String?): String {
        val (stem, suffix) = splitExt(name)
        val rawPref = if (locationLabel.isNullOrBlank()) "" else safeGroupName(locationLabel)
        val pref = cleanLocationLabel(locationLabel)
        for (p in listOf(rawPref, pref)) {
            if (p.isNotEmpty() && (stem == p || stem.startsWith(p + "_") || stem.startsWith(p + " "))) {
                return name
            }
        }
        if (pref.isEmpty()) return name
        return "${pref}_$stem$suffix"
    }

    /** destPath 가 parent 폴더 안(또는 같음)인지 확인 */
    fun isWithin(path: String, parent: String): Boolean {
        return try {
            val p = File(path).absoluteFile.normalize().path
            val d = File(parent).absoluteFile.normalize().path
            if (p == d) return true
            val prefix = if (d.endsWith(File.separator)) d else d + File.separator
            p.startsWith(prefix)
        } catch (e: Exception) {
            false
        }
    }

    fun isSamePath(a: String, b: String): Boolean {
        return try {
            File(a).canonicalPath == File(b).canonicalPath
        } catch (e: Exception) {
            File(a).absolutePath == File(b).absolutePath
        }
    }

    fun displayPath(path: String, baseDir: String): String {
        val rel = relativePath(path, baseDir)
        return if (rel != null) rel.ifEmpty { "." } else path
    }

    /** USB 등에서 건드리면 안 되는 하위 경로: Android/data, Android/obb */
    fun isRestrictedSubpath(relParts: List<String>): Boolean {
        val low = relParts.map { it.lowercase() }
        for (i in 0 until low.size - 1) {
            if (low[i] == "android" && (low[i + 1] == "data" || low[i + 1] == "obb")) return true
        }
        return false
    }

    /** 같은 이름이 있으면 덮어쓰지 않고 name_1.ext, name_2.ext ... */
    fun uniqueName(name: String, reserved: Set<String> = emptySet(), exists: (String) -> Boolean): String {
        if (!exists(name) && name !in reserved) return name
        val (stem, suffix) = splitExt(name)
        var n = 1
        while (true) {
            val candidate = "${stem}_$n$suffix"
            if (!exists(candidate) && candidate !in reserved) return candidate
            n++
        }
    }

    fun uniqueDestination(dest: File, reserved: MutableSet<String> = mutableSetOf()): File {
        if (!dest.exists() && dest.path !in reserved) return dest
        val (stem, suffix) = splitExt(dest.name)
        var n = 1
        while (true) {
            val candidate = File(dest.parentFile, "${stem}_$n$suffix")
            if (!candidate.exists() && candidate.path !in reserved) return candidate
            n++
        }
    }

    fun uniqueTmpPath(dest: File): File {
        var candidate = File(dest.parentFile, dest.name + ".copying")
        var n = 1
        while (candidate.exists()) {
            candidate = File(dest.parentFile, "${dest.name}.copying$n")
            n++
        }
        return candidate
    }
}
