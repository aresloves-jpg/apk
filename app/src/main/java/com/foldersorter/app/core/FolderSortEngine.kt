package com.foldersorter.app.core

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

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
    val optional: Boolean,
    val destMode: String = "source"   // "source"(원래 폴더) | "root"(고른 폴더) | "saf"(외장하드 SAF)
)

data class SortRunResult(
    val ok: Boolean,
    val error: String? = null,
    val moved: Int = 0,
    val errors: List<String> = emptyList(),
    val undoLogName: String? = null,
    val undoLogPath: String? = null,
    val duplicateSkipped: Int = 0
)

object FolderSortEngine {
    const val DOWNLOAD_DIR = "Download"
    const val KAKAO_REL = "Download/KakaoTalk"
    const val SCREENSHOT_REL = "Pictures/Screenshots"
    const val OLD_SCREENSHOT_DIR_NAME = "오래된캡처"
    const val DEFAULT_SCREENSHOT_DAYS = 30
    const val MAX_SCREENSHOT_DAYS = 3650
    const val SAF_VIRTUAL_ROOT = "/__saf_dest__"

    fun buildTargets(
        baseDir: File,
        download: Boolean,
        kakao: Boolean,
        screenshots: Boolean,
        days: Int,
        destRoot: File? = null,
        safDest: Boolean = false
    ): List<SortTarget> {
        val targets = ArrayList<SortTarget>()
        val catMode = when {
            safDest -> "saf"
            destRoot != null -> "root"
            else -> "source"
        }
        if (download) {
            targets.add(
                SortTarget(
                    key = "download",
                    label = "Download",
                    uiLabel = "다운로드 폴더",
                    source = File(baseDir, DOWNLOAD_DIR),
                    kind = "categories",
                    allowed = null,
                    destDir = if (catMode == "root") destRoot else null,
                    olderThanMs = 0L,
                    days = days,
                    optional = false,
                    destMode = catMode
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
                    destDir = if (catMode == "root") destRoot else null,
                    olderThanMs = 0L,
                    days = days,
                    optional = true,
                    destMode = catMode
                )
            )
        }
        if (screenshots) {
            val src = File(baseDir, SCREENSHOT_REL)
            val shotDest: File? = when (catMode) {
                "saf" -> null
                "root" -> File(destRoot, OLD_SCREENSHOT_DIR_NAME)
                else -> File(src, OLD_SCREENSHOT_DIR_NAME)
            }
            targets.add(
                SortTarget(
                    key = "screenshots",
                    label = "Screenshots",
                    uiLabel = "오래된 스크린샷",
                    source = src,
                    kind = "screenshots",
                    allowed = null,
                    destDir = shotDest,
                    olderThanMs = days * 24L * 3600L * 1000L,
                    days = days,
                    optional = true,
                    destMode = catMode
                )
            )
        }
        return targets
    }

    fun categoryOrderFor(target: SortTarget): List<String> {
        if (target.kind == "screenshots") return listOf(OLD_SCREENSHOT_DIR_NAME)
        return target.allowed ?: MediaTypes.CATEGORY_ORDER
    }

    fun scanTarget(
        target: SortTarget,
        logDir: File,
        nowMs: Long = System.currentTimeMillis(),
        reserved: MutableSet<String> = HashSet()
    ): SortTargetResult {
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
                val destBase = if (target.destMode == "saf") {
                    File(File(SAF_VIRTUAL_ROOT, target.key), OLD_SCREENSHOT_DIR_NAME)
                } else {
                    target.destDir ?: File(source, OLD_SCREENSHOT_DIR_NAME)
                }
                val dest = Names.uniqueDestination(File(destBase, name), reserved)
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
                val destDir = when (target.destMode) {
                    "root" -> File(target.destDir ?: source, category)
                    "saf" -> File(File(SAF_VIRTUAL_ROOT, target.key), category)
                    else -> File(source, category)
                }
                val dest = Names.uniqueDestination(File(destDir, name), reserved)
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
        nowMs: Long = System.currentTimeMillis(),
        destRoot: File? = null,
        destTreeUri: String? = null,
        destLabel: String? = null
    ): SortPreview {
        if (!download && !kakao && !screenshots) {
            return SortPreview(false, error = "정리할 폴더를 하나 이상 골라 주세요.")
        }
        val saf = !destTreeUri.isNullOrBlank()
        val root = if (saf) null else destRoot
        val targets = buildTargets(baseDir, download, kakao, screenshots, days.coerceIn(1, MAX_SCREENSHOT_DAYS), root, saf)
        val reserved = HashSet<String>()
        val results = targets.map { scanTarget(it, logDir, nowMs, reserved) }
        val totalMoves = results.sumOf { it.moves.size }
        val totalBytes = results.sumOf { r -> r.moves.sumOf { it.size } }
        val skippedTotal = results.sumOf { r -> r.skipped.values.sum() }
        return SortPreview(
            ok = true,
            error = null,
            results = results,
            totalMoves = totalMoves,
            totalBytes = totalBytes,
            skippedTotal = skippedTotal,
            destTreeUri = if (saf) destTreeUri else null,
            destLabel = destLabel?.takeIf { it.isNotBlank() },
            destRootPath = root?.absolutePath
        )
    }

    /** 미리보기에 있는 moves 를 실제로 이동하고 undo 로그를 저장합니다. (SAF 목적지는 복사+검증) */
    fun execute(
        preview: SortPreview,
        baseDir: File,
        logDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
        context: Context? = null
    ): SortRunResult {
        if (preview.destTreeUri != null) {
            return executeSaf(preview, context, isCancelled, onProgress)
        }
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

    /** SAF(외장하드·USB) 목적지로 복사 + SHA-256 검증. 원본은 그대로 두고 되돌리기 기록은 없습니다. */
    private fun executeSaf(
        preview: SortPreview,
        context: Context?,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int, String) -> Unit
    ): SortRunResult {
        val treeUri = preview.destTreeUri
        if (context == null || treeUri.isNullOrBlank()) {
            return SortRunResult(false, error = "외장하드(SAF) 저장 위치는 앱 화면에서만 사용할 수 있어요.")
        }
        val tree = SafDestTree(context, Uri.parse(treeUri))
        if (!tree.isUsable) {
            return SortRunResult(false, error = "외장하드 저장 위치에 접근할 수 없어요. [외장하드 다시 찾기]를 누른 뒤 외장하드를 다시 터치해 권한을 연결해 주세요.")
        }
        val allMoves = preview.results.flatMap { it.moves }
        if (allMoves.isEmpty()) {
            return SortRunResult(true, moved = 0)
        }
        val errors = ArrayList<String>()
        var saved = 0
        var duplicates = 0
        val total = allMoves.size
        var done = 0
        for (m in allMoves) {
            if (isCancelled()) break
            val src = File(m.src)
            onProgress(done, total, src.name)
            try {
                if (!src.exists()) {
                    errors.add("원본이 사라졌습니다: ${src.name}")
                    done++
                    continue
                }
                val size = src.length()
                val outcome = tree.copyFile(
                    relDir = m.category,
                    fileName = src.name,
                    srcSize = size,
                    srcShaProvider = { FileUtil.sha256File(src, isCancelled) },
                    openInput = {
                        try {
                            FileInputStream(src)
                        } catch (_: Exception) {
                            null
                        }
                    },
                    isCancelled = isCancelled,
                    onStep = { },
                    onResetProgress = { },
                    onProgress = { }
                )
                when (outcome.action) {
                    "copied" -> saved++
                    "duplicate_skipped" -> {
                        duplicates++
                        saved++
                    }
                    else -> errors.add("저장 실패: ${src.name} — ${outcome.error ?: "알 수 없는 오류"}")
                }
            } catch (e: Exception) {
                errors.add("저장 실패: ${src.name} (${e.message ?: e.javaClass.simpleName})")
            }
            done++
        }
        return SortRunResult(
            ok = errors.isEmpty(),
            error = if (errors.isEmpty()) null else "일부 파일을 외장하드에 저장하지 못했어요.",
            moved = saved,
            errors = errors,
            duplicateSkipped = duplicates
        )
    }

    fun summaryText(preview: SortPreview): String {
        if (!preview.ok) return preview.error ?: "미리보기 실패"
        val sb = StringBuilder()
        sb.append("옮길 파일: ${preview.totalMoves}개 · ${Formatting.formatSize(preview.totalBytes)}\n")
        val destLabel = preview.destLabel
        when {
            preview.destTreeUri != null ->
                sb.append("저장 위치: ${destLabel ?: "외장하드"} (복사+검증 · 원본 그대로)\n")
            preview.destRootPath != null ->
                sb.append("저장 위치: ${destLabel ?: preview.destRootPath}\n")
        }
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
