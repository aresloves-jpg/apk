package com.foldersorter.app.core

import org.json.JSONObject
import java.io.File

data class SortTarget(
    val key: String,
    val label: String,
    val uiLabel: String,
    val source: File,
    val kind: String,                 // "categories" | "screenshots"
    val allowed: List<String>?,
    val destDir: File?,
    val olderThanMs: Long,
    val days: Int,
    val optional: Boolean
)

data class SortRunResult(
    val ok: Boolean,
    val error: String? = null,
    val moved: Int = 0,
    val errors: List<String> = emptyList(),
    val undoLogName: String? = null,
    val undoLogPath: String? = null
)

object FolderSortEngine {
    const val DOWNLOAD_DIR = "Download"
    const val KAKAO_REL = "Download/KakaoTalk"
    const val SCREENSHOT_REL = "Pictures/Screenshots"
    const val OLD_SCREENSHOT_DIR_NAME = "오래된캡처"
    const val DEFAULT_SCREENSHOT_DAYS = 30
    const val MAX_SCREENSHOT_DAYS = 3650

    fun buildTargets(
        baseDir: File,
        download: Boolean,
        kakao: Boolean,
        screenshots: Boolean,
        days: Int
    ): List<SortTarget> {
        val targets = ArrayList<SortTarget>()
        if (download) {
            targets.add(
                SortTarget(
                    key = "download",
                    label = "Download",
                    uiLabel = "다운로드 폴더",
                    source = File(baseDir, DOWNLOAD_DIR),
                    kind = "categories",
                    allowed = null,
                    destDir = null,
                    olderThanMs = 0L,
                    days = days,
                    optional = false
                )
            )
        }
        if (kakao) {
            targets.add(
                SortTarget(
                    key = "kakao",
                    label = "KakaoTalk",
                    uiLabel = "카톡 받은 파일",
                    source = File(baseDir, KAKAO_REL),
                    kind = "categories",
                    allowed = MediaTypes.KAKAO_CATEGORIES,
                    destDir = null,
                    olderThanMs = 0L,
                    days = days,
                    optional = true
                )
            )
        }
        if (screenshots) {
            val src = File(baseDir, SCREENSHOT_REL)
            targets.add(
                SortTarget(
                    key = "screenshots",
                    label = "Screenshots",
                    uiLabel = "오래된 스크린샷",
                    source = src,
                    kind = "screenshots",
                    allowed = null,
                    destDir = File(src, OLD_SCREENSHOT_DIR_NAME),
                    olderThanMs = days * 24L * 3600L * 1000L,
                    days = days,
                    optional = true
                )
            )
        }
        return targets
    }

    fun categoryOrderFor(target: SortTarget): List<String> {
        if (target.kind == "screenshots") return listOf(OLD_SCREENSHOT_DIR_NAME)
        return target.allowed ?: MediaTypes.CATEGORY_ORDER
    }

    fun scanTarget(target: SortTarget, logDir: File, nowMs: Long = System.currentTimeMillis()): SortTargetResult {
        val source = target.source
        val moves = ArrayList<SortMove>()
        val skipped = LinkedHashMap<String, Int>()
        val errors = ArrayList<String>()
        var stayCount = 0

        fun skip(reason: String) {
            skipped[reason] = (skipped[reason] ?: 0) + 1
        }

        if (!source.exists()) {
            return SortTargetResult(target.key, target.label, target.uiLabel, false, false, emptyList(), emptyMap(), emptyList(), 0)
        }
        if (!source.isDirectory) {
            return SortTargetResult(
                target.key, target.label, target.uiLabel, false, true, emptyList(), emptyMap(),
                listOf("폴더가 아닙니다: ${source.path}"), 0
            )
        }
        val entries = try {
            source.listFiles()
        } catch (e: SecurityException) {
            null
        }
        if (entries == null) {
            return SortTargetResult(
                target.key, target.label, target.uiLabel, true, true, emptyList(), emptyMap(),
                listOf("권한 오류: ${source.path} — 모든 파일 접근 권한을 허용해 주세요."), 0
            )
        }

        val reserved = HashSet<String>()
        val sorted = entries.sortedBy { it.name }

        for (entry in sorted) {
            val name = entry.name
            val path = entry.absoluteFile
            try {
                if (FileUtil.isSymlink(path)) {
                    skip("링크")
                    continue
                }
                if (entry.isDirectory) {
                    skip("하위 폴더")
                    continue
                }
                if (!entry.isFile) {
                    skip("파일 아님")
                    continue
                }
            } catch (_: Exception) {
                skip("읽기 오류")
                continue
            }

            if (name.startsWith(".")) {
                skip("숨김 파일")
                continue
            }
            if (MediaTypes.isIncomplete(name, MediaTypes.INCOMPLETE_SUFFIXES)) {
                skip("임시/미완성 파일")
                continue
            }
            if (Names.isWithin(path.path, logDir.path)) {
                skip("로그 파일")
                continue
            }

            val stSize = try {
                if (!entry.canRead()) {
                    skip("읽기 오류")
                    continue
                }
                entry.length()
            } catch (_: Exception) {
                skip("읽기 오류")
                continue
            }
            val mtime = entry.lastModified()

            if (target.kind == "screenshots") {
                val age = nowMs - mtime
                if (age < target.olderThanMs) {
                    stayCount++
                    continue
                }
                val dest = Names.uniqueDestination(File(target.destDir, name), reserved)
                reserved.add(dest.path)
                moves.add(
                    SortMove(
                        src = path.path,
                        dst = dest.path,
                        target = target.label,
                        category = OLD_SCREENSHOT_DIR_NAME,
                        size = stSize,
                        mtimeNs = FileUtil.lastModifiedNanos(path)
                    )
                )
            } else {
                val category = MediaTypes.classify(name, target.allowed)
                val dest = Names.uniqueDestination(File(File(source, category), name), reserved)
                reserved.add(dest.path)
                moves.add(
                    SortMove(
                        src = path.path,
                        dst = dest.path,
                        target = target.label,
                        category = category,
                        size = stSize,
                        mtimeNs = FileUtil.lastModifiedNanos(path)
                    )
                )
            }
        }

        return SortTargetResult(
            key = target.key,
            label = target.label,
            uiLabel = target.uiLabel,
            exists = true,
            unreadable = false,
            moves = moves,
            skipped = skipped,
            errors = errors,
            stayCount = stayCount
        )
    }

    fun preview(
        baseDir: File,
        logDir: File,
        download: Boolean,
        kakao: Boolean,
        screenshots: Boolean,
        days: Int,
        nowMs: Long = System.currentTimeMillis()
    ): SortPreview {
        if (!download && !kakao && !screenshots) {
            return SortPreview(false, error = "정리할 폴더를 하나 이상 골라 주세요.")
        }
        val targets = buildTargets(baseDir, download, kakao, screenshots, days.coerceIn(1, MAX_SCREENSHOT_DAYS))
        val results = targets.map { scanTarget(it, logDir, nowMs) }
        val totalMoves = results.sumOf { it.moves.size }
        val totalBytes = results.sumOf { r -> r.moves.sumOf { it.size } }
        val skippedTotal = results.sumOf { r -> r.skipped.values.sum() }
        return SortPreview(true, null, results, totalMoves, totalBytes, skippedTotal)
    }

    /** 미리보기에 있는 moves 를 실제로 이동하고 undo 로그를 저장합니다. */
    fun execute(
        preview: SortPreview,
        baseDir: File,
        logDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): SortRunResult {
        val allMoves = preview.results.flatMap { it.moves }
        if (allMoves.isEmpty()) {
            return SortRunResult(true, moved = 0)
        }
        logDir.mkdirs()
        val logFile = FileUtil.makeLogPath(logDir, "undo")
        val undo = UndoData(
            createdAt = Formatting.isoNow(),
            status = "active",
            baseDir = baseDir.absolutePath,
            targets = allMoves.map { it.target }.distinct().sorted(),
            moves = mutableListOf(),
            errorCount = 0
        )
        val errors = ArrayList<String>()
        var done = 0
        val total = allMoves.size

        for (m in allMoves) {
            if (isCancelled()) break
            onProgress(done, total, File(m.src).name)
            val src = File(m.src)
            var dst = File(m.dst)
            try {
                if (!src.exists()) {
                    errors.add("원본이 사라졌습니다: ${src.path}")
                    done++
                    continue
                }
                dst.parentFile?.mkdirs()
                if (dst.exists()) {
                    dst = Names.uniqueDestination(dst)
                }
                val mtime = src.lastModified()
                if (!FileUtil.moveFile(src, dst)) {
                    errors.add("이동 실패: ${src.path} → ${dst.path}")
                    done++
                    continue
                }
                if (mtime > 0) {
                    try {
                        dst.setLastModified(mtime)
                    } catch (_: Exception) {
                    }
                }
                undo.moves.add(
                    UndoMove(
                        src = m.src,
                        dst = dst.path,
                        target = m.target,
                        category = m.category,
                        size = dst.length(),
                        mtimeNs = FileUtil.lastModifiedNanos(dst),
                        result = "moved"
                    )
                )
                undo.errorCount = errors.size
                try {
                    FileUtil.writeTextAtomic(logFile, UndoJson.toText(undo))
                } catch (_: Exception) {
                }
            } catch (e: Exception) {
                errors.add("이동 실패: ${src.path} (${e.message ?: e.javaClass.simpleName})")
            }
            done++
        }

        if (undo.moves.isEmpty()) {
            return SortRunResult(
                ok = errors.isEmpty(),
                error = if (errors.isEmpty()) null else "파일을 하나도 옮기지 못했어요.",
                moved = 0,
                errors = errors
            )
        }
        undo.errorCount = errors.size
        try {
            FileUtil.writeTextAtomic(logFile, UndoJson.toText(undo))
        } catch (e: Exception) {
            return SortRunResult(
                ok = false,
                error = "되돌리기 기록을 저장하지 못했어요: ${e.message}",
                moved = undo.moves.size,
                errors = errors,
                undoLogName = logFile.name,
                undoLogPath = logFile.path
            )
        }
        return SortRunResult(
            ok = errors.isEmpty(),
            error = if (errors.isEmpty()) null else "일부 파일을 옮기지 못했어요.",
            moved = undo.moves.size,
            errors = errors,
            undoLogName = logFile.name,
            undoLogPath = logFile.path
        )
    }

    fun summaryText(preview: SortPreview): String {
        if (!preview.ok) return preview.error ?: "미리보기 실패"
        val sb = StringBuilder()
        sb.append("옮길 파일: ${preview.totalMoves}개 · ${Formatting.formatSize(preview.totalBytes)}\n")
        for (r in preview.results) {
            sb.append("\n■ ${r.uiLabel}")
            if (!r.exists) {
                sb.append(" — 폴더 없음\n")
                continue
            }
            if (r.unreadable) {
                sb.append(" — 읽을 수 없음(권한 확인)\n")
                for (e in r.errors) sb.append("  · $e\n")
                continue
            }
            sb.append(" — 옮길 파일 ${r.moves.size}개")
            if (r.skipped.isNotEmpty()) sb.append(" · 건너뜀 ${r.skipped.values.sum()}개")
            if (r.stayCount > 0) sb.append(" · 최근 캡처 ${r.stayCount}개 유지")
            sb.append("\n")
            val groups = LinkedHashMap<String, Int>()
            for (m in r.moves) groups[m.category] = (groups[m.category] ?: 0) + 1
            if (groups.isNotEmpty()) {
                sb.append("  ")
                sb.append(groups.entries.joinToString(" · ") { "${it.key} ${it.value}개" })
                sb.append("\n")
            }
            if (r.skipped.isNotEmpty()) {
                sb.append("  건너뜀: ")
                sb.append(r.skipped.entries.joinToString(", ") { "${it.key} ${it.value}" })
                sb.append("\n")
            }
            if (r.moves.isNotEmpty()) {
                sb.append("  예: ")
                sb.append(r.moves.take(3).joinToString(" / ") { File(it.src).name })
                sb.append("\n")
            }
            for (e in r.errors) sb.append("  ! $e\n")
        }
        return sb.toString().trimEnd()
    }
}
