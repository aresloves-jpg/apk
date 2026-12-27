package com.foldersorter.app.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** 영상·사진 정리 작업 (이동 / 복사+SHA-256 검증) */
object MediaSorter {
    const val MOVE_TARGET_LABEL = "영상·사진"

    private class CancelledException : Exception()

    internal data class DestPlan(
        val dest: File?,
        val duplicate: Boolean,
        val srcSha: String?,
        val cancelled: Boolean
    )

    fun run(
        context: Context,
        options: VideoOptions,
        scan: ScanResult,
        baseDir: File,
        logDir: File,
        reporter: JobReporter
    ): JobOutcome {
        if (!scan.ok) {
            return JobOutcome("failed", scan.error ?: "미리보기 정보가 없어요.", scan.error)
        }
        val destFile: File? = options.destPath?.let { File(it) }
        val destTreeUri: Uri? = options.destTreeUri?.let { Uri.parse(it) }
        val canMove = options.transferMode == "move" && destFile != null && destTreeUri == null && options.sourceMode != "root_saf"
        return if (canMove) {
            runMove(context, options, scan, baseDir, logDir, destFile!!, reporter)
        } else {
            runCopy(context, options, scan, baseDir, logDir, destFile, destTreeUri, reporter)
        }
    }

    private fun buildReport(
        options: VideoOptions,
        scan: ScanResult,
        baseDir: File,
        mode: String,
        destLabel: String
    ): JSONObject {
        val report = JSONObject()
        report.put("version", 1)
        report.put("created_at", Formatting.isoNow())
        report.put("mode", mode)
        report.put("transfer_mode", if (mode == "move") "move" else "copy")
        report.put("status", "running")
        report.put("app", "folder_sorter_android")
        report.put("group_by", options.groupBy)
        report.put("min_mb", options.minMb)
        report.put("base_dir", baseDir.absolutePath)
        report.put("source_mode", if (options.sourceMode == "phone") "phone" else "root")
        report.put("source_root", options.sourceRoot ?: JSONObject.NULL)
        report.put("prefix_location", options.prefixLocation)
        report.put("remove_empty_dirs", options.removeEmptyDirs)
        report.put("usb_dir", destLabel)
        report.put("dest_dir", destLabel)
        report.put("delete_original", options.deleteOriginal && mode != "move")
        report.put("planned_count", scan.totalCount)
        report.put("planned_bytes", scan.totalBytes)
        report.put("removed_dirs", JSONArray())
        val warnings = JSONArray()
        for (w in scan.warnings) warnings.put(w)
        report.put("warnings", warnings)
        report.put("summary", JSONObject())
        report.put("files", JSONArray())
        return report
    }

    private fun summaryJson(c: JobCounters, planned: Int): JSONObject {
        val s = JSONObject()
        s.put("copied", c.copied)
        s.put("verified", c.verified)
        s.put("moved", c.moved)
        s.put("duplicate_skipped", c.duplicateSkipped)
        s.put("failed", c.failed)
        s.put("skipped_no_space", c.skippedNoSpace)
        s.put("original_deleted", c.originalDeleted)
        s.put("bytes_copied", c.bytesCopied)
        s.put("bytes_moved", c.bytesMoved)
        s.put("cancelled", c.cancelled)
        s.put("planned", planned)
        return s
    }

    fun entryJson(
        rec: MediaFile,
        dest: String?,
        sha256: String?,
        verified: Boolean,
        action: String,
        originalDeleted: Boolean = false,
        error: String? = null,
        destName: String? = null
    ): JSONObject {
        val o = JSONObject()
        o.put("source", rec.sourcePath ?: rec.sourceUri ?: JSONObject.NULL)
        o.put("dest", dest ?: JSONObject.NULL)
        o.put("group", rec.group)
        o.put("kind", rec.kind)
        o.put("location", rec.location)
        o.put("source_name", rec.origName)
        o.put("name", destName ?: rec.destName)
        o.put("size", rec.size)
        o.put("mtime", Formatting.isoNow(rec.mtimeMs))
        o.put("sha256", sha256 ?: JSONObject.NULL)
        o.put("verified", verified)
        o.put("action", action)
        o.put("original_deleted", originalDeleted)
        o.put("error", error ?: JSONObject.NULL)
        return o
    }

    internal fun hashSource(context: Context, rec: MediaFile, isCancelled: () -> Boolean): String? {
        return if (rec.sourcePath != null) {
            FileUtil.sha256File(File(rec.sourcePath), isCancelled)
        } else {
            val uri = rec.sourceUri?.let { Uri.parse(it) } ?: return null
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileUtil.sha256Stream(input, isCancelled)
            }
        }
    }

    internal fun openSourceInput(context: Context, rec: MediaFile): InputStream? {
        return if (rec.sourcePath != null) {
            FileInputStream(File(rec.sourcePath))
        } else {
            val uri = rec.sourceUri?.let { Uri.parse(it) } ?: return null
            context.contentResolver.openInputStream(uri)
        }
    }

    internal fun deleteOriginal(context: Context, rec: MediaFile): Boolean {
        return try {
            if (rec.sourcePath != null) {
                File(rec.sourcePath).delete()
            } else {
                val uri = rec.sourceUri?.let { Uri.parse(it) } ?: return false
                context.contentResolver.delete(uri, null, null) > 0
            }
        } catch (_: Exception) {
            false
        }
    }

    /** File 목적지에서 이름 충돌/중복을 결정합니다. */
    internal fun planDestinationFile(
        context: Context,
        groupDir: File,
        rec: MediaFile,
        reporter: JobReporter,
        onCompare: () -> Unit
    ): DestPlan {
        val (stem, suffix) = Names.splitExt(rec.destName)
        var srcSha: String? = null
        var n = 0
        while (true) {
            val cand = File(groupDir, if (n == 0) rec.destName else "${stem}_$n$suffix")
            if (!cand.exists()) {
                return DestPlan(cand, false, srcSha, false)
            }
            if (cand.isFile && cand.length() == rec.size) {
                onCompare()
                if (srcSha == null) {
                    srcSha = hashSource(context, rec, reporter::isCancelled)
                    if (srcSha == null && reporter.isCancelled()) {
                        return DestPlan(cand, false, null, true)
                    }
                }
                val candSha = FileUtil.sha256File(cand, reporter::isCancelled)
                if (candSha == null && reporter.isCancelled()) {
                    return DestPlan(cand, false, null, true)
                }
                if (candSha != null && srcSha != null && candSha == srcSha) {
                    return DestPlan(cand, true, srcSha, false)
                }
            }
            n++
        }
    }

    // ------------------------------------------------------------------
    //  이동 모드 (같은 저장 장치 · 추가 공간 0)
    // ------------------------------------------------------------------

    private fun runMove(
        context: Context,
        options: VideoOptions,
        scan: ScanResult,
        baseDir: File,
        logDir: File,
        destDir: File,
        reporter: JobReporter
    ): JobOutcome {
        if (!logDir.mkdirs() && !logDir.isDirectory) {
            return JobOutcome("failed", "기록 폴더에 쓸 수 없어요: ${logDir.path}", "기록 폴더에 쓸 수 없어요: ${logDir.path}")
        }
        val files = scan.files
        val reportFile = FileUtil.makeLogPath(logDir, "video_usb")
        val report = buildReport(options, scan, baseDir, "move", destDir.path)
        val filesArr = report.getJSONArray("files")
        val counters = JobCounters()
        val warnings = ArrayList<String>(scan.warnings)

        val undoFile = FileUtil.makeLogPath(logDir, "undo")
        val undo = UndoData(
            createdAt = Formatting.isoNow(),
            status = "active",
            kind = "video_move",
            baseDir = baseDir.absolutePath,
            sourceMode = if (options.sourceMode == "phone") "phone" else "root",
            sourceRoot = if (options.sourceMode == "phone") null else options.sourceRoot,
            targets = listOf(MOVE_TARGET_LABEL),
            moves = mutableListOf(),
            removedDirs = mutableListOf(),
            errorCount = 0
        )

        fun saveReport() {
            report.put("summary", summaryJson(counters, files.size))
            try {
                FileUtil.writeTextAtomic(reportFile, report.toString(2))
            } catch (e: Exception) {
                reporter.setError("기록 파일을 저장하지 못했어요: ${e.message}")
            }
        }

        fun saveUndo() {
            if (undo.moves.isEmpty() && undo.removedDirs.isEmpty()) return
            undo.errorCount = counters.failed
            try {
                FileUtil.writeTextAtomic(undoFile, UndoJson.toText(undo))
                report.put("undo_log", undoFile.name)
            } catch (e: Exception) {
                reporter.setError("되돌리기 기록을 저장하지 못했어요: ${e.message}")
            }
        }

        saveReport()
        reporter.setCounters(counters)
        reporter.setStep("이동 준비 중...")

        var fatalError: String? = null
        var cancelled = false

        for ((idx0, rec) in files.withIndex()) {
            val idx = idx0 + 1
            if (cancelled || reporter.isCancelled()) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함 (이동 안 함)"))
                reporter.finishCurrent(0)
                saveReport()
                continue
            }
            val srcPath = rec.sourcePath
            if (srcPath == null) {
                counters.failed++
                reporter.setCounters(counters)
                filesArr.put(entryJson(rec, null, null, false, "failed", error = "원본 경로가 없어요."))
                reporter.finishCurrent(rec.size)
                saveReport()
                continue
            }
            val src = File(srcPath)
            val groupDir = File(destDir, rec.group)
            reporter.setCurrent(idx, rec.destName, rec.size)
            try {
                reporter.setStep("다음 파일 확인 중...")
                val plan = planDestinationFile(context, groupDir, rec, reporter) {
                    reporter.setStep("이미 있는 파일과 비교 중...")
                    reporter.setCurrentProgress(0)
                }
                if (plan.cancelled) throw CancelledException()
                if (plan.duplicate) {
                    counters.duplicateSkipped++
                    reporter.setCounters(counters)
                    filesArr.put(entryJson(rec, plan.dest?.path, plan.srcSha, true, "duplicate_skipped"))
                    reporter.finishCurrent(rec.size)
                    saveReport()
                    continue
                }
                var dest = plan.dest ?: File(groupDir, rec.destName)
                if (!groupDir.exists() && !groupDir.mkdirs()) {
                    throw IOException("저장 위치에 폴더를 만들 수 없어요: ${groupDir.path}")
                }
                reporter.setStep("이동 중...")
                reporter.setCurrentProgress(rec.size)
                if (dest.exists()) {
                    val plan2 = planDestinationFile(context, groupDir, rec, reporter) {
                        reporter.setStep("이미 있는 파일과 비교 중...")
                        reporter.setCurrentProgress(0)
                    }
                    if (plan2.cancelled) throw CancelledException()
                    if (plan2.duplicate) {
                        counters.duplicateSkipped++
                        reporter.setCounters(counters)
                        filesArr.put(entryJson(rec, plan2.dest?.path, plan2.srcSha, true, "duplicate_skipped"))
                        reporter.finishCurrent(rec.size)
                        saveReport()
                        continue
                    }
                    dest = plan2.dest ?: dest
                }
                if (!src.exists()) throw IOException("원본 파일이 사라졌어요: ${src.name}")
                val same = StorageMath.sameDevice(src, dest.parentFile ?: destDir)
                if (same == false) {
                    throw IOException("다른 저장 장치(USB 등)로는 이동(즉시 옮기기)을 할 수 없어요. '복사 + SHA-256 검증'을 골라 주세요.")
                }
                val mtimeNs = FileUtil.lastModifiedNanos(src)
                val sizeNow = src.length()
                if (!FileUtil.moveFile(src, dest)) {
                    throw IOException("파일을 옮기지 못했어요: ${src.name}")
                }
                if (rec.mtimeMs > 0) {
                    try {
                        dest.setLastModified(rec.mtimeMs)
                    } catch (_: Exception) {
                    }
                }
                counters.moved++
                counters.bytesMoved += rec.size
                reporter.setCounters(counters)
                undo.moves.add(
                    UndoMove(
                        src = src.absolutePath,
                        dst = dest.absolutePath,
                        target = MOVE_TARGET_LABEL,
                        category = rec.group,
                        size = sizeNow,
                        mtimeNs = mtimeNs,
                        result = "moved"
                    )
                )
                saveUndo()
                filesArr.put(entryJson(rec, dest.path, null, false, "moved", destName = dest.name))
                reporter.finishCurrent(rec.size)
                saveReport()
            } catch (_: CancelledException) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함 (이동 안 함)"))
                reporter.finishCurrent(0)
                saveReport()
            } catch (e: Exception) {
                counters.failed++
                reporter.setCounters(counters)
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                filesArr.put(entryJson(rec, null, null, false, "failed", error = msg))
                reporter.finishCurrent(rec.size)
                saveReport()
            }
        }

        // ---- 다 옮긴 뒤 '정말 텅 빈' 기존 폴더만 아래에서 위로 정리 ----
        if (options.removeEmptyDirs && undo.moves.isNotEmpty() && fatalError == null) {
            val roots = scan.cleanupRoots.map { File(it) }.filter { it.isDirectory }
            if (roots.isNotEmpty()) {
                val removed = MediaScanner.removeEmptySourceDirs(roots, baseDir, destDir, logDir, warnings)
                if (removed.isNotEmpty()) {
                    undo.removedDirs.addAll(removed)
                    counters.removedDirs = removed.size
                    reporter.setCounters(counters)
                    saveUndo()
                }
            }
        }

        report.put("removed_dirs", JSONArray(undo.removedDirs))
        val warningArr = JSONArray()
        for (w in warnings) warningArr.put(w)
        report.put("warnings", warningArr)

        val outcome: JobOutcome
        if (fatalError != null) {
            report.put("status", "failed")
            outcome = JobOutcome(
                "failed",
                "이동 중 예상치 못한 문제가 생겼어요. 이미 옮긴 파일은 되돌리기 기록으로 되돌릴 수 있어요.",
                fatalError
            )
        } else if (cancelled) {
            report.put("status", "cancelled")
            val msg = if (counters.moved > 0) {
                "중단했어요. 이미 옮긴 ${counters.moved}개는 그대로 있고, 기록 탭에서 되돌릴 수 있어요."
            } else {
                "중단했어요. 옮긴 파일은 없어요."
            }
            outcome = JobOutcome("cancelled", msg, null)
        } else {
            report.put("status", "completed")
            var msg = "영상·사진 ${counters.moved}개를 옮겼어요 (추가 공간 0)."
            val extras = ArrayList<String>()
            if (counters.duplicateSkipped > 0) extras.add("이미 있어 건너뜀 ${counters.duplicateSkipped}개")
            if (counters.failed > 0) extras.add("실패 ${counters.failed}개")
            if (counters.removedDirs > 0) extras.add("빈 폴더 ${counters.removedDirs}개 정리")
            if (extras.isNotEmpty()) msg += " (" + extras.joinToString(", ") + ")"
            outcome = JobOutcome("completed", msg, null)
        }
        report.put("finished_at", Formatting.isoNow())
        if (undo.moves.isNotEmpty()) {
            undo.moves.sortBy { it.src }
            saveUndo()
        }
        saveReport()
        reporter.setCounters(counters)
        return outcome
    }

    // ------------------------------------------------------------------
    //  복사 + SHA-256 검증 모드 (File 목적지 / SAF 목적지)
    // ------------------------------------------------------------------

    private fun runCopy(
        context: Context,
        options: VideoOptions,
        scan: ScanResult,
        baseDir: File,
        logDir: File,
        destFile: File?,
        destTreeUri: Uri?,
        reporter: JobReporter
    ): JobOutcome {
        if (!logDir.mkdirs() && !logDir.isDirectory) {
            return JobOutcome("failed", "기록 폴더에 쓸 수 없어요: ${logDir.path}", "기록 폴더에 쓸 수 없어요: ${logDir.path}")
        }
        val safDest: SafDestTree? = if (destTreeUri != null) SafDestTree(context, destTreeUri) else null
        if (destTreeUri != null && (safDest == null || !safDest.isUsable)) {
            return JobOutcome("failed", "저장 위치에 접근할 수 없어요. [SAF로 고르기]로 다시 골라 주세요.", "SAF 목적지 접근 불가")
        }
        val files = scan.files
        val destLabel = options.destPath ?: options.destTreeUri ?: options.destLabel
        val reportFile = FileUtil.makeLogPath(logDir, "video_usb")
        val report = buildReport(options, scan, baseDir, "run", destLabel)
        val filesArr = report.getJSONArray("files")
        val counters = JobCounters()
        val warnings = ArrayList<String>(scan.warnings)

        fun saveReport() {
            report.put("summary", summaryJson(counters, files.size))
            try {
                FileUtil.writeTextAtomic(reportFile, report.toString(2))
            } catch (e: Exception) {
                reporter.setError("기록 파일을 저장하지 못했어요: ${e.message}")
            }
        }

        saveReport()
        reporter.setCounters(counters)
        reporter.setStep("복사 준비 중...")

        var fatalError: String? = null
        var cancelled = false
        var stoppedNoSpace = false

        for ((idx0, rec) in files.withIndex()) {
            val idx = idx0 + 1
            if (cancelled || reporter.isCancelled()) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함"))
                reporter.finishCurrent(0)
                saveReport()
                continue
            }
            if (stoppedNoSpace) {
                counters.skippedNoSpace++
                reporter.setCounters(counters)
                filesArr.put(
                    entryJson(rec, null, null, false, "skipped_no_space", error = "저장 공간 부족으로 중단되어 복사하지 않음")
                )
                reporter.finishCurrent(rec.size)
                saveReport()
                continue
            }
            reporter.setCurrent(idx, rec.destName, rec.size)
            try {
                if (safDest != null) {
                    // ---- SAF 목적지 ----
                    reporter.setStep("다음 파일 확인 중...")
                    val outcome = safDest.copyFile(
                        relDir = StorageLabels.joinRelDir(options.destSubDir, rec.group),
                        fileName = rec.destName,
                        srcSize = rec.size,
                        srcShaProvider = { hashSource(context, rec, reporter::isCancelled) },
                        openInput = { openSourceInput(context, rec) },
                        isCancelled = reporter::isCancelled,
                        onStep = { reporter.setStep(it) },
                        onResetProgress = { reporter.setCurrentProgress(it) },
                        onProgress = { reporter.addCurrentProgress(it) }
                    )
                    if (outcome.cancelled || outcome.action == "cancelled") {
                        throw CancelledException()
                    }
                    when (outcome.action) {
                        "duplicate_skipped" -> {
                            counters.duplicateSkipped++
                            reporter.setCounters(counters)
                            filesArr.put(
                                entryJson(rec, outcome.destUri, outcome.sha256, true, "duplicate_skipped", destName = outcome.destName)
                            )
                        }
                        "copied" -> {
                            counters.copied++
                            counters.verified++
                            counters.bytesCopied += rec.size
                            var deleted = false
                            var deleteError: String? = null
                            if (options.deleteOriginal) {
                                if (deleteOriginal(context, rec)) {
                                    deleted = true
                                    counters.originalDeleted++
                                } else {
                                    deleteError = "복사는 성공했지만 원본 삭제 실패"
                                }
                            }
                            reporter.setCounters(counters)
                            filesArr.put(
                                entryJson(
                                    rec, outcome.destUri, outcome.sha256, true, "copied",
                                    originalDeleted = deleted, error = deleteError, destName = outcome.destName
                                )
                            )
                        }
                        else -> {
                            counters.failed++
                            reporter.setCounters(counters)
                            filesArr.put(
                                entryJson(rec, outcome.destUri, outcome.sha256, false, "failed", error = outcome.error, destName = outcome.destName)
                            )
                        }
                    }
                    reporter.finishCurrent(rec.size)
                    saveReport()
                    continue
                }

                // ---- File 목적지 ----
                val targetDir = destFile ?: throw IOException("저장 위치가 없어요.")
                val groupDir = File(targetDir, rec.group)
                reporter.setStep("다음 파일 확인 중...")
                val plan = planDestinationFile(context, groupDir, rec, reporter) {
                    reporter.setStep("이미 있는 파일과 비교 중...")
                    reporter.setCurrentProgress(0)
                }
                if (plan.cancelled) throw CancelledException()
                if (plan.duplicate) {
                    counters.duplicateSkipped++
                    reporter.setCounters(counters)
                    filesArr.put(entryJson(rec, plan.dest?.path, plan.srcSha, true, "duplicate_skipped"))
                    reporter.finishCurrent(rec.size)
                    saveReport()
                    continue
                }

                // 복사 직전 남은 공간 재확인
                val freeNow = StorageMath.freeBytes(targetDir)
                if (freeNow != null && freeNow < rec.size + Fat32.SPACE_SAFETY_MARGIN_BYTES) {
                    stoppedNoSpace = true
                    counters.skippedNoSpace++
                    reporter.setCounters(counters)
                    filesArr.put(
                        entryJson(rec, null, null, false, "skipped_no_space", error = "저장 공간 부족으로 중단되어 복사하지 않음")
                    )
                    reporter.finishCurrent(rec.size)
                    saveReport()
                    continue
                }

                var dest = plan.dest ?: File(groupDir, rec.destName)
                if (!groupDir.exists() && !groupDir.mkdirs()) {
                    throw IOException("저장 위치에 폴더를 만들 수 없어요: ${groupDir.path}")
                }
                val tmp = Names.uniqueTmpPath(dest)
                var copiedBytes = 0L
                var copySha: String? = null
                try {
                    reporter.setStep("복사 중...")
                    reporter.setCurrentProgress(0)
                    val input = openSourceInput(context, rec) ?: throw IOException("원본 파일을 열 수 없어요: ${rec.origName}")
                    input.use { inp ->
                        FileOutputStream(tmp).use { out ->
                            copySha = FileUtil.copyAndHash(inp, out, reporter::isCancelled) { chunk ->
                                copiedBytes += chunk
                                reporter.addCurrentProgress(chunk)
                            }
                        }
                    }
                    if (copySha == null) throw CancelledException()
                    reporter.setStep("SHA-256 검증 중...")
                    reporter.setCurrentProgress(rec.size)
                    val dstSha = FileUtil.sha256File(tmp, reporter::isCancelled)
                    if (dstSha == null) throw CancelledException()
                    val dstSize = tmp.length()
                    if (copiedBytes != rec.size || dstSize != rec.size || dstSha != copySha) {
                        tmp.delete()
                        counters.failed++
                        reporter.setCounters(counters)
                        filesArr.put(
                            entryJson(
                                rec, dest.path, copySha, false, "failed",
                                error = "검증 실패: 원본(${rec.size} bytes)과 복사본(${dstSize} bytes)이 달라 복사본을 지우고 원본은 그대로 두었어요."
                            )
                        )
                        reporter.finishCurrent(rec.size)
                        saveReport()
                        continue
                    }
                    // 복사하는 동안 목적지에 다른 파일이 생겼다면 다시 이름을 정합니다.
                    if (dest.exists()) {
                        val plan2 = planDestinationFile(context, groupDir, rec, reporter) {
                            reporter.setStep("이미 있는 파일과 비교 중...")
                            reporter.setCurrentProgress(0)
                        }
                        if (plan2.cancelled) throw CancelledException()
                        if (plan2.duplicate) {
                            tmp.delete()
                            counters.duplicateSkipped++
                            reporter.setCounters(counters)
                            filesArr.put(entryJson(rec, plan2.dest?.path, plan2.srcSha ?: copySha, true, "duplicate_skipped"))
                            reporter.finishCurrent(rec.size)
                            saveReport()
                            continue
                        }
                        dest = plan2.dest ?: dest
                    }
                    if (rec.mtimeMs > 0) {
                        try {
                            tmp.setLastModified(rec.mtimeMs)
                        } catch (_: Exception) {
                        }
                    }
                    var movedOk = tmp.renameTo(dest)
                    if (!movedOk) {
                        try {
                            Files.move(tmp.toPath(), dest.toPath())
                            movedOk = dest.exists() && !tmp.exists()
                        } catch (_: Exception) {
                            movedOk = false
                        }
                    }
                    if (!movedOk) {
                        throw IOException("복사한 파일을 최종 위치로 옮기지 못했어요: ${dest.name}")
                    }
                } catch (ce: CancelledException) {
                    try {
                        if (tmp.exists()) tmp.delete()
                    } catch (_: Exception) {
                    }
                    throw ce
                } catch (e: Exception) {
                    try {
                        if (tmp.exists()) tmp.delete()
                    } catch (_: Exception) {
                    }
                    throw e
                }

                counters.copied++
                counters.verified++
                counters.bytesCopied += rec.size
                var deleted = false
                var deleteError: String? = null
                if (options.deleteOriginal) {
                    if (deleteOriginal(context, rec)) {
                        deleted = true
                        counters.originalDeleted++
                    } else {
                        deleteError = "복사는 성공했지만 원본 삭제 실패"
                    }
                }
                reporter.setCounters(counters)
                filesArr.put(
                    entryJson(
                        rec, dest.path, copySha, true, "copied",
                        originalDeleted = deleted, error = deleteError, destName = dest.name
                    )
                )
                reporter.finishCurrent(rec.size)
                saveReport()
            } catch (_: CancelledException) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함"))
                reporter.finishCurrent(0)
                saveReport()
            } catch (e: Exception) {
                counters.failed++
                reporter.setCounters(counters)
                var msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                if (e is IOException && Fat32.isRisk(rec.size)) {
                    msg += " — 4GB 이상 파일은 FAT32 USB에 넣을 수 없어요. USB를 exFAT로 포맷해 주세요."
                }
                filesArr.put(entryJson(rec, null, null, false, "failed", error = msg))
                reporter.finishCurrent(rec.size)
                saveReport()
            }
        }

        // ---- 복사 후 원본 삭제까지 한 경우: 텅 빈 기존 폴더 정리 ----
        var removedDirs: List<String> = emptyList()
        if (options.deleteOriginal && options.removeEmptyDirs && counters.originalDeleted > 0 &&
            fatalError == null && options.sourceMode != "root_saf"
        ) {
            val roots = scan.cleanupRoots.map { File(it) }.filter { it.isDirectory }
            if (roots.isNotEmpty()) {
                removedDirs = MediaScanner.removeEmptySourceDirs(roots, baseDir, destFile, logDir, warnings)
                counters.removedDirs = removedDirs.size
                reporter.setCounters(counters)
            }
        }
        report.put("removed_dirs", JSONArray(removedDirs))
        val warningArr = JSONArray()
        for (w in warnings) warningArr.put(w)
        report.put("warnings", warningArr)

        val outcome: JobOutcome
        if (fatalError != null) {
            report.put("status", "failed")
            outcome = JobOutcome(
                "failed",
                "복사 중 예상치 못한 문제가 생겼어요. 이미 끝난 파일은 그대로 남아 있어요.",
                fatalError
            )
        } else if (cancelled) {
            report.put("status", "cancelled")
            outcome = JobOutcome(
                "cancelled",
                "중단했어요. 이미 복사+검증이 끝난 파일은 그대로 남아 있어요. (복사하던 파일은 지웠어요.)",
                null
            )
        } else {
            report.put("status", "completed")
            var msg = "영상·사진 ${counters.verified}개를 복사+검증했어요."
            val extras = ArrayList<String>()
            if (counters.duplicateSkipped > 0) extras.add("이미 있어 건너뜀 ${counters.duplicateSkipped}개")
            if (counters.failed > 0) extras.add("실패 ${counters.failed}개")
            if (counters.skippedNoSpace > 0) extras.add("공간 부족으로 못 함 ${counters.skippedNoSpace}개")
            if (counters.originalDeleted > 0) extras.add("원본 삭제 ${counters.originalDeleted}개")
            if (counters.removedDirs > 0) extras.add("빈 폴더 ${counters.removedDirs}개 정리")
            if (extras.isNotEmpty()) msg += " (" + extras.joinToString(", ") + ")"
            outcome = JobOutcome("completed", msg, null)
        }
        report.put("finished_at", Formatting.isoNow())
        saveReport()
        reporter.setCounters(counters)
        return outcome
    }
}
