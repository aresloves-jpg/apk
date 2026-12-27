package com.foldersorter.app.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class SortTarget(
    val key: String,
    val label: String,
    val uiLabel: String,
    val source: File,
    val kind: String,                 // "categories" | "screenshots"
    val allowed: List<String>?,
    val destDir: File?,               // "root" 모드의 실제 목적지 루트 ("만들 폴더 이름" 포함)
    val olderThanMs: Long,
    val days: Int,
    val optional: Boolean,
    val destMode: String = "source",  // "source"(원래 폴더) | "root"(고른 폴더) | "saf"(SAF 트리)
    val customFolderName: String? = null, // 다듬은 "만들 폴더 이름" (없으면 null)
    val safSubDir: String? = null,    // SAF 목적지 기본 하위 폴더 (예: "정리됨")
    val custom: CustomSourceFolder? = null // 직접 추가한 대상 폴더 (null 이면 기본 대상)
)

data class SortRunResult(
    val ok: Boolean,
    val error: String? = null,
    val moved: Int = 0,
    val errors: List<String> = emptyList(),
    val undoLogName: String? = null,
    val undoLogPath: String? = null,
    val duplicateSkipped: Int = 0,
    val safSourceDeleted: Int = 0,        // SAF 대상 폴더에서 복사+검증 후 원본까지 지운 개수
    val safSourceDeleteFailed: Int = 0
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
        safDest: Boolean = false,
        customSources: List<CustomSourceFolder> = emptyList(),
        destSubDir: String? = null,
        customFolderName: String? = null
    ): List<SortTarget> {
        val custom = sanitizeFolderName(customFolderName).takeIf { it.isNotEmpty() }
        val safSub = destSubDir?.trim('/')?.takeIf { it.isNotEmpty() }
        val catMode = when {
            safDest -> "saf"
            destRoot != null -> "root"
            else -> "source"
        }
        val effRoot: File? = if (catMode == "root" && destRoot != null) {
            if (custom == null) destRoot else File(destRoot, custom)
        } else null
        val targets = ArrayList<SortTarget>()

        fun addBuiltIn(
            key: String,
            label: String,
            ui: String,
            source: File,
            kind: String,
            allowed: List<String>?,
            optional: Boolean,
            olderMs: Long
        ) {
            targets.add(
                SortTarget(
                    key = key,
                    label = label,
                    uiLabel = ui,
                    source = source,
                    kind = kind,
                    allowed = allowed,
                    destDir = effRoot,
                    olderThanMs = olderMs,
                    days = days,
                    optional = optional,
                    destMode = catMode,
                    customFolderName = custom,
                    safSubDir = if (catMode == "saf") safSub else null
                )
            )
        }

        if (download) {
            addBuiltIn(
                "download", "Download", "다운로드 폴더",
                File(baseDir, DOWNLOAD_DIR), "categories", null, false, 0L
            )
        }
        if (kakao) {
            addBuiltIn(
                "kakao", "KakaoTalk", "카톡 받은 파일",
                File(baseDir, KAKAO_REL), "categories", MediaTypes.KAKAO_CATEGORIES, true, 0L
            )
        }
        if (screenshots) {
            addBuiltIn(
                "screenshots", "Screenshots", "오래된 스크린샷",
                File(baseDir, SCREENSHOT_REL), "screenshots", null, true,
                days * 24L * 3600L * 1000L
            )
        }
        // 직접 추가한 대상 폴더
        customSources.forEachIndexed { idx, cs ->
            // SAF 대상 폴더 + 제자리 정리("원래 폴더별로 정리") → 그 SAF 트리 안의 종류별 폴더로 이동(복사+검증)
            val mode = if (cs.sourceKind == CustomSources.KIND_SAF && catMode == "source") "saf" else catMode
            val key = "custom_${idx}_${Integer.toHexString(cs.key.hashCode())}"
            targets.add(
                SortTarget(
                    key = key,
                    label = cs.label,
                    uiLabel = cs.label,
                    source = File(cs.location),
                    kind = "categories",
                    allowed = null,
                    destDir = effRoot,
                    olderThanMs = 0L,
                    days = days,
                    optional = false,
                    destMode = mode,
                    customFolderName = custom,
                    safSubDir = if (mode == "saf") safSub else null,
                    custom = cs
                )
            )
        }
        return targets
    }

    fun categoryOrderFor(target: SortTarget): List<String> {
        if (target.kind == "screenshots") return listOf(OLD_SCREENSHOT_DIR_NAME)
        return target.allowed ?: MediaTypes.CATEGORY_ORDER
    }

    /** 카테고리 폴더가 만들어질 기준 폴더 ("만들 폴더 이름" 포함) */
    private fun destBaseFor(target: SortTarget): File {
        return when (target.destMode) {
            "saf" -> {
                val rel = StorageLabels.joinRelDir(target.safSubDir, target.customFolderName)
                if (rel.isEmpty()) File(SAF_VIRTUAL_ROOT, target.key)
                else File(File(SAF_VIRTUAL_ROOT, target.key), rel)
            }
            "root" -> target.destDir ?: target.source
            else -> if (target.customFolderName.isNullOrEmpty()) target.source
            else File(target.source, target.customFolderName)
        }
    }

    fun scanTarget(
        target: SortTarget,
        logDir: File,
        nowMs: Long = System.currentTimeMillis(),
        reserved: MutableSet<String> = HashSet(),
        context: Context? = null
    ): SortTargetResult {
        val cs = target.custom
        if (cs != null && cs.sourceKind == CustomSources.KIND_SAF) {
            return scanSafCustomTarget(target, nowMs, reserved, context)
        }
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
        val baseDirForDest = destBaseFor(target)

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
                val destBase = File(baseDirForDest, OLD_SCREENSHOT_DIR_NAME)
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
                val destBase = File(baseDirForDest, category)
                val dest = Names.uniqueDestination(File(destBase, name), reserved)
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

    /** 직접 추가한 SAF 대상 폴더: 바로 아래 파일만 읽어 종류별 폴더로 보냅니다. (실행은 복사+검증 후 원본 삭제 = 이동) */
    private fun scanSafCustomTarget(
        target: SortTarget,
        nowMs: Long,
        reserved: MutableSet<String>,
        context: Context?
    ): SortTargetResult {
        val cs = target.custom!!
        val key = target.key
        val label = target.label
        val ui = target.uiLabel
        if (context == null) {
            return SortTargetResult(
                key, label, ui, true, true, emptyList(), emptyMap(),
                listOf("외장하드/SAF 대상 폴더는 앱 화면에서만 미리 볼 수 있어요."), 0
            )
        }
        val entries = try {
            SafOps.listSourceEntries(context, Uri.parse(cs.location))
        } catch (_: Exception) {
            null
        }
        if (entries == null) {
            return SortTargetResult(
                key, label, ui, false, true, emptyList(), emptyMap(),
                listOf("폴더에 접근할 수 없어요: ${cs.label}. SAF 권한이 끊겼으면 폴더를 다시 추가해 주세요."), 0
            )
        }
        val moves = ArrayList<SortMove>()
        val skipped = LinkedHashMap<String, Int>()
        val errors = ArrayList<String>()
        var stayCount = 0

        fun skip(reason: String) {
            skipped[reason] = (skipped[reason] ?: 0) + 1
        }

        val destBaseForDest = destBaseFor(target)
        for (e in entries.sortedBy { it.name }) {
            val name = e.name
            if (e.isDirectory) {
                skip("하위 폴더")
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
            if (e.size < 0) {
                skip("읽기 오류")
                continue
            }
            if (target.kind == "screenshots") {
                val age = nowMs - e.mtimeMs
                if (age < target.olderThanMs) {
                    stayCount++
                    continue
                }
                val destBase = File(destBaseForDest, OLD_SCREENSHOT_DIR_NAME)
                val dest = Names.uniqueDestination(File(destBase, name), reserved)
                reserved.add(dest.path)
                moves.add(
                    SortMove(
                        src = e.uri, dst = dest.path, target = label,
                        category = OLD_SCREENSHOT_DIR_NAME, size = e.size,
                        mtimeNs = e.mtimeMs * 1_000_000L
                    )
                )
            } else {
                val category = MediaTypes.classify(name, target.allowed)
                val destBase = File(destBaseForDest, category)
                val dest = Names.uniqueDestination(File(destBase, name), reserved)
                reserved.add(dest.path)
                moves.add(
                    SortMove(
                        src = e.uri, dst = dest.path, target = label,
                        category = category, size = e.size,
                        mtimeNs = e.mtimeMs * 1_000_000L
                    )
                )
            }
        }
        return SortTargetResult(key, label, ui, true, false, moves, skipped, errors, stayCount)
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
        destLabel: String? = null,
        customSources: List<CustomSourceFolder> = emptyList(),
        destSubDir: String? = null,
        customFolderName: String? = null,
        context: Context? = null
    ): SortPreview {
        if (!download && !kakao && !screenshots && customSources.isEmpty()) {
            return SortPreview(false, error = "정리할 폴더를 하나 이상 골라 주세요.")
        }
        val saf = !destTreeUri.isNullOrBlank()
        val root = if (saf) null else destRoot
        val targets = buildTargets(
            baseDir, download, kakao, screenshots, days.coerceIn(1, MAX_SCREENSHOT_DAYS),
            root, saf, customSources, destSubDir, customFolderName
        )
        val safeCustom = sanitizeFolderName(customFolderName).takeIf { it.isNotEmpty() }
        val reserved = HashSet<String>()
        val results = targets.map { scanTarget(it, logDir, nowMs, reserved, context) }
        val totalMoves = results.sumOf { it.moves.size }
        val totalBytes = results.sumOf { r -> r.moves.sumOf { it.size } }
        val skippedTotal = results.sumOf { r -> r.skipped.values.sum() }

        val trees = LinkedHashMap<String, String>()
        if (saf && destTreeUri != null) {
            for (t in targets) trees[t.key] = destTreeUri
        } else {
            for (t in targets) {
                val cs = t.custom
                if (cs != null && cs.sourceKind == CustomSources.KIND_SAF && t.destMode == "saf") {
                    trees[t.key] = cs.location
                }
            }
        }
        val hasSafSource = targets.any { it.custom?.sourceKind == CustomSources.KIND_SAF }
        val effectiveSub = if (saf) StorageLabels.joinRelDir(destSubDir, safeCustom).takeIf { it.isNotEmpty() } else null
        return SortPreview(
            ok = true,
            error = null,
            results = results,
            totalMoves = totalMoves,
            totalBytes = totalBytes,
            skippedTotal = skippedTotal,
            destTreeUri = if (saf) destTreeUri else null,
            destLabel = destLabel?.takeIf { it.isNotBlank() },
            destRootPath = root?.absolutePath,
            destSubDir = effectiveSub,
            customFolderName = safeCustom,
            hasSafSource = hasSafSource,
            safDestTrees = trees
        )
    }

    /** 미리보기에 있는 moves 를 실제로 이동하고 undo 로그를 저장합니다. (SAF 목적지·SAF 대상은 복사+검증) */
    fun execute(
        preview: SortPreview,
        baseDir: File,
        logDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
        context: Context? = null
    ): SortRunResult {
        val hasSafVirtualDst = preview.results.any { r -> r.moves.any { it.dst.startsWith(SAF_VIRTUAL_ROOT) } }
        if (preview.destTreeUri != null || preview.hasSafSource || hasSafVirtualDst) {
            return executeSaf(preview, baseDir, logDir, context, isCancelled, onProgress)
        }
        return executeFileMoves(preview, baseDir, logDir, isCancelled, onProgress)
    }

    /** 일반 File → File 이동 + undo JSON (기존 v1.1.0 동작 그대로) */
    private fun executeFileMoves(
        preview: SortPreview,
        baseDir: File,
        logDir: File,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int, String) -> Unit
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

    private fun virtualParts(dstPath: String): List<String> {
        val rel = dstPath.removePrefix(SAF_VIRTUAL_ROOT).trimStart('/')
        return rel.split('/').filter { it.isNotEmpty() }
    }

    /**
     * SAF 가 포함된 실행 경로.
     *  - SAF 목적지로 복사: 기존 동작(파일 원본 → 복사+검증, 원본 그대로)
     *  - SAF 대상 폴더(직접 추가): 복사+검증이 끝난 원본 문서를 지워 이동 처리
     *  - SAF 대상 폴더 → 일반 File: 복사+검증 후 원본 문서 삭제
     *  - 섞여 있는 일반 File 이동은 undo JSON 에 기록
     */
    private fun executeSaf(
        preview: SortPreview,
        baseDir: File,
        logDir: File,
        context: Context?,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int, String) -> Unit
    ): SortRunResult {
        if (context == null) {
            return SortRunResult(false, error = "외장하드(SAF) 저장 위치는 앱 화면에서만 사용할 수 있어요.")
        }
        val allMoves = preview.results.flatMap { it.moves }
        if (allMoves.isEmpty()) {
            return SortRunResult(true, moved = 0)
        }
        val errors = ArrayList<String>()
        var saved = 0
        var duplicates = 0
        var safSourceDeleted = 0
        var safSourceDeleteFailed = 0
        val treeCache = HashMap<String, SafDestTree?>()

        fun treeFor(uri: String): SafDestTree? = treeCache.getOrPut(uri) {
            val t = SafDestTree(context, Uri.parse(uri))
            if (t.isUsable) t else null
        }

        // SAF 목적지 트리 접근 확인
        val neededTrees = LinkedHashSet<String>()
        for (m in allMoves) {
            if (m.dst.startsWith(SAF_VIRTUAL_ROOT)) {
                val parts = virtualParts(m.dst)
                val key = parts.firstOrNull() ?: ""
                val uri = preview.safDestTrees[key] ?: preview.destTreeUri
                if (uri != null) neededTrees.add(uri)
            }
        }
        for (uri in neededTrees) {
            if (treeFor(uri) == null) {
                return SortRunResult(false, error = "외장하드 저장 위치에 접근할 수 없어요. [외장하드 다시 찾기]를 누른 뒤 외장하드를 다시 터치해 권한을 연결해 주세요.")
            }
        }

        // 섞여 있는 일반 File → File 이동은 undo 로그에 기록
        val undoMoves = ArrayList<UndoMove>()
        var undoLogFile: File? = null
        fun flushUndo() {
            if (undoMoves.isEmpty()) return
            try {
                logDir.mkdirs()
                val f = undoLogFile ?: FileUtil.makeLogPath(logDir, "undo").also { undoLogFile = it }
                val data = UndoData(
                    createdAt = Formatting.isoNow(),
                    status = "active",
                    baseDir = baseDir.absolutePath,
                    targets = undoMoves.map { it.target }.distinct().sorted(),
                    moves = undoMoves.toMutableList(),
                    errorCount = errors.size
                )
                FileUtil.writeTextAtomic(f, UndoJson.toText(data))
            } catch (_: Exception) {
            }
        }

        val total = allMoves.size
        var done = 0
        for (m in allMoves) {
            if (isCancelled()) break
            val srcIsSaf = m.src.startsWith("content://")
            val srcUri = if (srcIsSaf) Uri.parse(m.src) else null
            val srcFile = if (!srcIsSaf) File(m.src) else null
            val srcName = if (srcIsSaf) SafOps.documentName(context, srcUri!!) else srcFile!!.name
            onProgress(done, total, srcName)
            try {
                if (srcFile != null && !srcFile.exists()) {
                    errors.add("원본이 사라졌어요: $srcName")
                    done++
                    continue
                }
                val dstIsSaf = m.dst.startsWith(SAF_VIRTUAL_ROOT)
                if (dstIsSaf) {
                    val parts = virtualParts(m.dst)
                    val targetKey = parts.firstOrNull() ?: ""
                    val treeUri = preview.safDestTrees[targetKey] ?: preview.destTreeUri
                    if (treeUri == null) {
                        errors.add("저장 위치를 찾지 못했어요: $srcName")
                        done++
                        continue
                    }
                    val tree = treeFor(treeUri)
                    if (tree == null) {
                        errors.add("저장 위치에 접근할 수 없어요: $srcName")
                        done++
                        continue
                    }
                    val fileName = parts.lastOrNull() ?: srcName
                    val relDir = parts.drop(1).dropLast(1).joinToString("/")
                    val outcome = tree.copyFile(
                        relDir = relDir,
                        fileName = fileName,
                        srcSize = m.size,
                        srcShaProvider = {
                            try {
                                if (srcUri != null) SafOps.hashUri(context, srcUri, isCancelled)
                                else FileUtil.sha256File(srcFile!!, isCancelled)
                            } catch (_: Exception) {
                                null
                            }
                        },
                        openInput = {
                            try {
                                if (srcUri != null) context.contentResolver.openInputStream(srcUri)
                                else FileInputStream(srcFile!!)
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
                        "copied" -> {
                            saved++
                            if (srcUri != null) {
                                if (SafOps.deleteDocument(context, srcUri)) {
                                    safSourceDeleted++
                                } else {
                                    safSourceDeleteFailed++
                                    errors.add("복사+검증은 됐지만 원본을 지우지 못했어요: $srcName")
                                }
                            }
                        }
                        "duplicate_skipped" -> {
                            duplicates++
                            saved++
                        }
                        else -> errors.add("저장 실패: $srcName — ${outcome.error ?: "알 수 없는 오류"}")
                    }
                } else {
                    // 실제 File 목적지
                    var target = File(m.dst)
                    if (srcUri != null) {
                        // SAF 대상 폴더 → 일반 File: 복사+검증 후 원본 문서 삭제
                        target.parentFile?.mkdirs()
                        if (target.exists()) {
                            if (target.isFile && target.length() == m.size) {
                                val existingSha = try { FileUtil.sha256File(target, isCancelled) } catch (_: Exception) { null }
                                val srcSha = try { SafOps.hashUri(context, srcUri, isCancelled) } catch (_: Exception) { null }
                                if (existingSha != null && srcSha != null && existingSha == srcSha) {
                                    duplicates++
                                    saved++
                                    done++
                                    continue
                                }
                            }
                            target = Names.uniqueDestination(target)
                        }
                        val tmp = Names.uniqueTmpPath(target)
                        var copySha: String? = null
                        val input = context.contentResolver.openInputStream(srcUri)
                            ?: throw IOException("원본 파일을 열 수 없어요: $srcName")
                        input.use { inp ->
                            FileOutputStream(tmp).use { out ->
                                copySha = FileUtil.copyAndHash(inp, out, isCancelled) { }
                            }
                        }
                        if (copySha == null) {
                            try { tmp.delete() } catch (_: Exception) { }
                            continue
                        }
                        val dstSha = FileUtil.sha256File(tmp, isCancelled)
                        val dstSize = tmp.length()
                        if (dstSha == null || dstSha != copySha || dstSize != m.size) {
                            try { tmp.delete() } catch (_: Exception) { }
                            errors.add("검증 실패: $srcName — 복사본을 지우고 원본은 그대로 두었어요.")
                        } else {
                            if (m.mtimeNs > 0) {
                                try { tmp.setLastModified(m.mtimeNs / 1_000_000L) } catch (_: Exception) { }
                            }
                            var okMove = tmp.renameTo(target)
                            if (!okMove) {
                                try {
                                    java.nio.file.Files.move(tmp.toPath(), target.toPath())
                                    okMove = target.exists() && !tmp.exists()
                                } catch (_: Exception) {
                                    okMove = false
                                }
                            }
                            if (!okMove) {
                                try { tmp.delete() } catch (_: Exception) { }
                                errors.add("파일을 최종 위치로 옮기지 못했어요: $srcName")
                            } else {
                                saved++
                                if (SafOps.deleteDocument(context, srcUri)) {
                                    safSourceDeleted++
                                } else {
                                    safSourceDeleteFailed++
                                    errors.add("복사+검증은 됐지만 원본을 지우지 못했어요: $srcName")
                                }
                            }
                        }
                    } else {
                        // 일반 File → File (SAF 대상과 섞인 제자리 정리): 이동 + undo 기록
                        if (target.exists()) target = Names.uniqueDestination(target)
                        target.parentFile?.mkdirs()
                        val mtime = srcFile!!.lastModified()
                        if (!FileUtil.moveFile(srcFile, target)) {
                            errors.add("이동 실패: ${srcFile.path} → ${target.path}")
                        } else {
                            if (mtime > 0) {
                                try { target.setLastModified(mtime) } catch (_: Exception) { }
                            }
                            saved++
                            undoMoves.add(
                                UndoMove(
                                    src = m.src,
                                    dst = target.path,
                                    target = m.target,
                                    category = m.category,
                                    size = target.length(),
                                    mtimeNs = FileUtil.lastModifiedNanos(target),
                                    result = "moved"
                                )
                            )
                            flushUndo()
                        }
                    }
                }
            } catch (e: Exception) {
                errors.add("처리 실패: $srcName (${e.message ?: e.javaClass.simpleName})")
            }
            done++
        }
        flushUndo()

        val ok = errors.isEmpty()
        val err = when {
            ok -> null
            saved == 0 && duplicates == 0 -> "파일을 하나도 처리하지 못했어요."
            else -> "일부 파일을 처리하지 못했어요."
        }
        return SortRunResult(
            ok = ok,
            error = err,
            moved = saved,
            errors = errors,
            undoLogName = undoLogFile?.name,
            undoLogPath = undoLogFile?.path,
            duplicateSkipped = duplicates,
            safSourceDeleted = safSourceDeleted,
            safSourceDeleteFailed = safSourceDeleteFailed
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
            preview.destRootPath != null || destLabel != null ->
                sb.append("저장 위치: ${destLabel ?: preview.destRootPath}\n")
        }
        if (preview.hasSafSource) {
            sb.append("외장하드/SAF 대상 폴더: 복사+검증 후 원본 삭제(이동) · 되돌리기 기록 없음\n")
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
                sb.append(r.moves.take(3).joinToString(" / ") { File(it.src).name.ifBlank { it.src.substringAfterLast('/') } })
                sb.append("\n")
            }
            for (e in r.errors) sb.append("  ! $e\n")
        }
        return sb.toString().trimEnd()
    }
}
