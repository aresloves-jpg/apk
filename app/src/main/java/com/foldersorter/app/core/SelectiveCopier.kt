package com.foldersorter.app.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

data class SelectiveSelection(
    val key: String,
    val name: String,
    val relPath: String,
    val isDir: Boolean,
    val isSaf: Boolean,
    val filePath: String?,
    val docUri: String?
)

data class SelectiveOptions(
    val sourceRootPath: String?,
    val sourceRootTreeUri: String?,
    val destPath: String?,
    val destTreeUri: String?,
    val destLabel: String,
    val deleteOriginal: Boolean,
    val removeEmptyDirs: Boolean,
    val selections: List<SelectiveSelection>,
    val destSubDir: String? = null // SAF 목적지 하위 폴더 (예: "정리됨")
)

data class SelectionScan(
    val files: List<SelectiveSourceFile>,
    val warnings: List<String>,
    val totalBytes: Long,
    val fat32Files: List<Fat32File>,
    val videoCount: Int,
    val photoCount: Int
)

/** 선택 복사 (체크한 폴더·파일만 목적지로 복사+SHA-256 검증) */
object SelectiveCopier {
    private class CancelledException : Exception()

    fun scan(context: Context, options: SelectiveOptions, logDir: File? = null): SelectionScan {
        val warnings = ArrayList<String>()
        val files = expand(context, options, warnings, logDir)
        val fat = MediaScanner.buildFat32List(files.map { toMediaFile(it) })
        return SelectionScan(
            files = files,
            warnings = warnings,
            totalBytes = files.sumOf { it.size },
            fat32Files = fat,
            videoCount = files.count { it.kind == MediaTypes.VIDEO_KIND },
            photoCount = files.count { it.kind == MediaTypes.PHOTO_KIND }
        )
    }

    private fun toMediaFile(f: SelectiveSourceFile): MediaFile {
        val relDir = f.relPath.substringBeforeLast('/', "")
        return MediaFile(
            sourcePath = f.sourceFile?.absolutePath,
            sourceUri = f.sourceUri,
            displayPath = f.relPath,
            origName = f.name,
            destName = f.name,
            size = f.size,
            mtimeMs = f.mtimeMs,
            group = relDir,
            kind = f.kind,
            location = relDir,
            sourceLabel = ""
        )
    }

    fun expand(context: Context, options: SelectiveOptions, warnings: MutableList<String>, logDir: File? = null): List<SelectiveSourceFile> {
        val out = ArrayList<SelectiveSourceFile>()
        val seen = HashSet<String>()
        val destFile: File? = options.destPath?.let { File(it) }

        if (options.sourceRootTreeUri != null) {
            for (sel in options.selections) {
                val uriStr = sel.docUri ?: continue
                val uri = Uri.parse(uriStr)
                val doc = try {
                    DocumentFile.fromTreeUri(context, uri) ?: DocumentFile.fromSingleUri(context, uri)
                } catch (_: Exception) {
                    null
                }
                if (doc == null || !doc.exists()) {
                    warnings.add("선택한 항목을 찾을 수 없어요: ${sel.relPath.ifEmpty { sel.name }}")
                    continue
                }
                if (sel.isDir) {
                    val files = SafOps.collectFiles(doc, sel.relPath, warnings)
                    for (f in files) {
                        if (seen.add(f.sourceUri ?: "")) out.add(f)
                    }
                } else {
                    val name = doc.name ?: sel.name
                    if (name.startsWith(".")) continue
                    if (MediaTypes.isIncomplete(name, MediaTypes.MEDIA_INCOMPLETE_SUFFIXES)) continue
                    val size = try { doc.length() } catch (_: Exception) { 0L }
                    val mtime = try { doc.lastModified() } catch (_: Exception) { 0L }
                    val f = SelectiveSourceFile(
                        sourceFile = null,
                        sourceUri = doc.uri.toString(),
                        relPath = sel.relPath,
                        name = name,
                        size = size,
                        mtimeMs = mtime,
                        kind = MediaTypes.selectiveKind(name)
                    )
                    if (seen.add(f.sourceUri!!)) out.add(f)
                }
            }
            out.sortBy { it.relPath }
            return out
        }

        val root = options.sourceRootPath?.let { File(it) } ?: return out
        fun addFile(full: File, rel: String) {
            if (MediaTypes.isIncomplete(full.name, MediaTypes.MEDIA_INCOMPLETE_SUFFIXES)) return
            val canonical = try { full.canonicalPath } catch (_: Exception) { full.absolutePath }
            if (!seen.add(canonical)) return
            val size = try { full.length() } catch (_: Exception) { 0L }
            out.add(
                SelectiveSourceFile(
                    sourceFile = full,
                    sourceUri = null,
                    relPath = rel,
                    name = full.name,
                    size = size,
                    mtimeMs = full.lastModified(),
                    kind = MediaTypes.selectiveKind(full.name)
                )
            )
        }

        fun walk(dir: File, relBase: String) {
            val children = dir.listFiles()
            if (children == null) {
                if (dir.canRead()) warnings.add("폴더를 읽을 수 없어요: ${relBase.ifEmpty { "." }}")
                return
            }
            for (c in children.sortedBy { it.name }) {
                if (c.name.startsWith(".")) continue
                if (FileUtil.isSymlink(c)) {
                    warnings.add("링크(바로가기)는 건너뛰었어요: ${relBase.ifEmpty { "" }}/${c.name}")
                    continue
                }
                val rel = if (relBase.isEmpty()) c.name else "$relBase/${c.name}"
                if (c.isDirectory) {
                    val parts = rel.split('/')
                    if (Names.isRestrictedSubpath(parts)) {
                        warnings.add("건드리면 안 되는 폴더라 건너뛰었어요: $rel")
                        continue
                    }
                    if (destFile != null && (Names.isSamePath(c.path, destFile.path) || Names.isWithin(c.path, destFile.path))) continue
                    if (logDir != null && (Names.isWithin(c.path, logDir.path) || Names.isSamePath(c.path, logDir.path))) continue
                    walk(c, rel)
                } else if (c.isFile) {
                    addFile(c, rel)
                }
            }
        }

        for (sel in options.selections) {
            val full = if (sel.relPath.isEmpty()) root else File(root, sel.relPath)
            if (!full.exists()) {
                warnings.add("선택한 항목을 찾을 수 없어요: ${sel.relPath.ifEmpty { sel.name }}")
                continue
            }
            if (sel.isDir) {
                if (destFile != null && (Names.isSamePath(full.path, destFile.path) || Names.isWithin(full.path, destFile.path))) {
                    warnings.add("저장 위치 안의 폴더는 건너뛰었어요: ${sel.relPath}")
                    continue
                }
                val relParts = sel.relPath.split('/').filter { it.isNotEmpty() }
                if (relParts.isNotEmpty() && Names.isRestrictedSubpath(relParts)) {
                    warnings.add("건드리면 안 되는 폴더라 건너뛰었어요: ${sel.relPath}")
                    continue
                }
                if (logDir != null && Names.isWithin(full.path, logDir.path)) {
                    warnings.add("기록(로그) 폴더는 건너뛰었어요: ${sel.relPath}")
                    continue
                }
                walk(full, sel.relPath)
            } else {
                if (destFile != null && Names.isSamePath(full.path, destFile.path)) continue
                addFile(full, sel.relPath)
            }
        }
        out.sortBy { it.relPath }
        return out
    }

    private fun buildReport(options: SelectiveOptions, scan: SelectionScan, baseDir: File): JSONObject {
        val report = JSONObject()
        report.put("version", 1)
        report.put("created_at", Formatting.isoNow())
        report.put("mode", "selective")
        report.put("selective", true)
        report.put("job_kind", "selective")
        report.put("transfer_mode", "copy")
        report.put("status", "running")
        report.put("app", "folder_sorter_android")
        report.put("group_by", JSONObject.NULL)
        report.put("min_mb", JSONObject.NULL)
        report.put("base_dir", baseDir.absolutePath)
        report.put("source_mode", "root")
        report.put("source_root", options.sourceRootPath ?: options.sourceRootTreeUri ?: JSONObject.NULL)
        report.put("prefix_location", false)
        report.put("remove_empty_dirs", options.removeEmptyDirs && options.deleteOriginal)
        report.put("usb_dir", options.destLabel)
        report.put("dest_dir", options.destLabel)
        report.put("delete_original", options.deleteOriginal)
        val items = JSONArray()
        for (s in options.selections) {
            val o = JSONObject()
            o.put("rel", s.relPath)
            o.put("name", s.name)
            o.put("kind", if (s.isDir) "dir" else "file")
            items.put(o)
        }
        report.put("items", items)
        report.put("planned_count", scan.files.size)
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
        s.put("moved", 0)
        s.put("duplicate_skipped", c.duplicateSkipped)
        s.put("failed", c.failed)
        s.put("skipped_no_space", c.skippedNoSpace)
        s.put("original_deleted", c.originalDeleted)
        s.put("bytes_copied", c.bytesCopied)
        s.put("bytes_moved", 0)
        s.put("cancelled", c.cancelled)
        s.put("planned", planned)
        return s
    }

    private fun openSourceInput(context: Context, f: SelectiveSourceFile): java.io.InputStream? {
        return if (f.sourceFile != null) {
            java.io.FileInputStream(f.sourceFile)
        } else {
            val uri = f.sourceUri?.let { Uri.parse(it) } ?: return null
            context.contentResolver.openInputStream(uri)
        }
    }

    private fun hashSource(context: Context, f: SelectiveSourceFile, isCancelled: () -> Boolean): String? {
        return if (f.sourceFile != null) {
            FileUtil.sha256File(f.sourceFile, isCancelled)
        } else {
            val uri = f.sourceUri?.let { Uri.parse(it) } ?: return null
            context.contentResolver.openInputStream(uri)?.use { FileUtil.sha256Stream(it, isCancelled) }
        }
    }

    private fun deleteSource(context: Context, f: SelectiveSourceFile): Boolean {
        return try {
            if (f.sourceFile != null) f.sourceFile.delete()
            else {
                val uri = f.sourceUri?.let { Uri.parse(it) } ?: return false
                context.contentResolver.delete(uri, null, null) > 0
            }
        } catch (_: Exception) {
            false
        }
    }

    fun run(
        context: Context,
        options: SelectiveOptions,
        scan: SelectionScan,
        baseDir: File,
        logDir: File,
        reporter: JobReporter
    ): JobOutcome {
        val destFile: File? = options.destPath?.let { File(it) }
        val destTreeUri: Uri? = options.destTreeUri?.let { Uri.parse(it) }
        if (destFile == null && destTreeUri == null) {
            return JobOutcome("failed", "저장 위치(USB 등)를 골라 주세요.", "저장 위치 없음")
        }
        if (options.sourceRootTreeUri != null && destTreeUri != null) {
            return JobOutcome(
                "failed",
                "SAF 원본에서 SAF 저장 위치로는 한 번에 복사할 수 없어요. 둘 중 하나는 일반 폴더로 골라 주세요.",
                "saf_to_saf"
            )
        }
        if (!logDir.mkdirs() && !logDir.isDirectory) {
            return JobOutcome("failed", "기록 폴더에 쓸 수 없어요: ${logDir.path}", "기록 폴더에 쓸 수 없어요")
        }
        if (scan.files.isEmpty()) {
            return JobOutcome(
                "failed",
                "선택한 항목에서 복사할 파일을 찾지 못했어요.",
                scan.warnings.firstOrNull() ?: "선택한 항목이 비어 있어요."
            )
        }
        val safDest: SafDestTree? = if (destTreeUri != null) SafDestTree(context, destTreeUri) else null
        if (destTreeUri != null && (safDest == null || !safDest.isUsable)) {
            return JobOutcome("failed", "저장 위치에 접근할 수 없어요. [SAF로 고르기]로 다시 골라 주세요.", "SAF 목적지 접근 불가")
        }

        val files = scan.files
        val warnings = ArrayList<String>(scan.warnings)
        val reportFile = FileUtil.makeLogPath(logDir, "video_usb")
        val report = buildReport(options, scan, baseDir)
        val filesArr = report.getJSONArray("files")
        val counters = JobCounters()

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
        reporter.setStep("선택 복사 준비 중...")

        var cancelled = false
        var stoppedNoSpace = false

        for ((idx0, f) in files.withIndex()) {
            val idx = idx0 + 1
            val rec = toMediaFile(f)
            if (cancelled || reporter.isCancelled()) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(MediaSorter.entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함"))
                reporter.finishCurrent(0)
                saveReport()
                continue
            }
            if (stoppedNoSpace) {
                counters.skippedNoSpace++
                reporter.setCounters(counters)
                filesArr.put(
                    MediaSorter.entryJson(rec, null, null, false, "skipped_no_space", error = "저장 공간 부족으로 중단되어 복사하지 않음")
                )
                reporter.finishCurrent(f.size)
                saveReport()
                continue
            }
            reporter.setCurrent(idx, f.name, f.size)
            try {
                val relDir = f.relPath.substringBeforeLast('/', "")
                if (safDest != null) {
                    reporter.setStep("다음 파일 확인 중...")
                    val outcome = safDest.copyFile(
                        relDir = StorageLabels.joinRelDir(options.destSubDir, relDir),
                        fileName = f.name,
                        srcSize = f.size,
                        srcShaProvider = { hashSource(context, f, reporter::isCancelled) },
                        openInput = { openSourceInput(context, f) },
                        isCancelled = reporter::isCancelled,
                        onStep = { reporter.setStep(it) },
                        onResetProgress = { reporter.setCurrentProgress(it) },
                        onProgress = { reporter.addCurrentProgress(it) }
                    )
                    if (outcome.cancelled || outcome.action == "cancelled") throw CancelledException()
                    when (outcome.action) {
                        "duplicate_skipped" -> {
                            counters.duplicateSkipped++
                            reporter.setCounters(counters)
                            filesArr.put(
                                MediaSorter.entryJson(rec, outcome.destUri, outcome.sha256, true, "duplicate_skipped", destName = outcome.destName)
                            )
                        }
                        "copied" -> {
                            counters.copied++
                            counters.verified++
                            counters.bytesCopied += f.size
                            var deleted = false
                            var deleteError: String? = null
                            if (options.deleteOriginal) {
                                if (deleteSource(context, f)) {
                                    deleted = true
                                    counters.originalDeleted++
                                } else {
                                    deleteError = "복사는 성공했지만 원본 삭제 실패"
                                }
                            }
                            reporter.setCounters(counters)
                            filesArr.put(
                                MediaSorter.entryJson(
                                    rec, outcome.destUri, outcome.sha256, true, "copied",
                                    originalDeleted = deleted, error = deleteError, destName = outcome.destName
                                )
                            )
                        }
                        else -> {
                            counters.failed++
                            reporter.setCounters(counters)
                            filesArr.put(
                                MediaSorter.entryJson(rec, outcome.destUri, outcome.sha256, false, "failed", error = outcome.error, destName = outcome.destName)
                            )
                        }
                    }
                    reporter.finishCurrent(f.size)
                    saveReport()
                    continue
                }

                // ---- File 목적지 ----
                val targetDir = destFile ?: throw IOException("저장 위치가 없어요.")
                val groupDir = if (relDir.isEmpty()) targetDir else File(targetDir, relDir)
                reporter.setStep("다음 파일 확인 중...")
                val plan = MediaSorter.planDestinationFile(context, groupDir, rec, reporter) {
                    reporter.setStep("이미 있는 파일과 비교 중...")
                    reporter.setCurrentProgress(0)
                }
                if (plan.cancelled) throw CancelledException()
                if (plan.duplicate) {
                    counters.duplicateSkipped++
                    reporter.setCounters(counters)
                    filesArr.put(MediaSorter.entryJson(rec, plan.dest?.path, plan.srcSha, true, "duplicate_skipped"))
                    reporter.finishCurrent(f.size)
                    saveReport()
                    continue
                }
                val freeNow = StorageMath.freeBytes(targetDir)
                if (freeNow != null && freeNow < f.size + Fat32.SPACE_SAFETY_MARGIN_BYTES) {
                    stoppedNoSpace = true
                    counters.skippedNoSpace++
                    reporter.setCounters(counters)
                    filesArr.put(
                        MediaSorter.entryJson(rec, null, null, false, "skipped_no_space", error = "저장 공간 부족으로 중단되어 복사하지 않음")
                    )
                    reporter.finishCurrent(f.size)
                    saveReport()
                    continue
                }
                var dest = plan.dest ?: File(groupDir, f.name)
                if (!groupDir.exists() && !groupDir.mkdirs()) {
                    throw IOException("저장 위치에 폴더를 만들 수 없어요: ${groupDir.path}")
                }
                val tmp = Names.uniqueTmpPath(dest)
                var copiedBytes = 0L
                var copySha: String? = null
                try {
                    reporter.setStep("복사 중...")
                    reporter.setCurrentProgress(0)
                    val input = openSourceInput(context, f) ?: throw IOException("원본 파일을 열 수 없어요: ${f.name}")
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
                    reporter.setCurrentProgress(f.size)
                    val dstSha = FileUtil.sha256File(tmp, reporter::isCancelled)
                    if (dstSha == null) throw CancelledException()
                    val dstSize = tmp.length()
                    if (copiedBytes != f.size || dstSize != f.size || dstSha != copySha) {
                        tmp.delete()
                        counters.failed++
                        reporter.setCounters(counters)
                        filesArr.put(
                            MediaSorter.entryJson(
                                rec, dest.path, copySha, false, "failed",
                                error = "검증 실패: 원본(${f.size} bytes)과 복사본(${dstSize} bytes)이 달라 복사본을 지우고 원본은 그대로 두었어요."
                            )
                        )
                        reporter.finishCurrent(f.size)
                        saveReport()
                        continue
                    }
                    if (dest.exists()) {
                        val plan2 = MediaSorter.planDestinationFile(context, groupDir, rec, reporter) {
                            reporter.setStep("이미 있는 파일과 비교 중...")
                            reporter.setCurrentProgress(0)
                        }
                        if (plan2.cancelled) throw CancelledException()
                        if (plan2.duplicate) {
                            tmp.delete()
                            counters.duplicateSkipped++
                            reporter.setCounters(counters)
                            filesArr.put(MediaSorter.entryJson(rec, plan2.dest?.path, plan2.srcSha ?: copySha, true, "duplicate_skipped"))
                            reporter.finishCurrent(f.size)
                            saveReport()
                            continue
                        }
                        dest = plan2.dest ?: dest
                    }
                    if (f.mtimeMs > 0) {
                        try {
                            tmp.setLastModified(f.mtimeMs)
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
                counters.bytesCopied += f.size
                var deleted = false
                var deleteError: String? = null
                if (options.deleteOriginal) {
                    if (deleteSource(context, f)) {
                        deleted = true
                        counters.originalDeleted++
                    } else {
                        deleteError = "복사는 성공했지만 원본 삭제 실패"
                    }
                }
                reporter.setCounters(counters)
                filesArr.put(
                    MediaSorter.entryJson(
                        rec, dest.path, copySha, true, "copied",
                        originalDeleted = deleted, error = deleteError, destName = dest.name
                    )
                )
                reporter.finishCurrent(f.size)
                saveReport()
            } catch (_: CancelledException) {
                cancelled = true
                counters.cancelled++
                reporter.setCounters(counters)
                filesArr.put(MediaSorter.entryJson(rec, null, null, false, "cancelled", error = "사용자가 중단함"))
                reporter.finishCurrent(0)
                saveReport()
            } catch (e: Exception) {
                counters.failed++
                reporter.setCounters(counters)
                var msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                if (e is IOException && Fat32.isRisk(f.size)) {
                    msg += " — 4GB 이상 파일은 FAT32 USB에 넣을 수 없어요. USB를 exFAT로 포맷해 주세요."
                }
                filesArr.put(MediaSorter.entryJson(rec, null, null, false, "failed", error = msg))
                reporter.finishCurrent(f.size)
                saveReport()
            }
        }

        // ---- 복사 후 원본 삭제까지 한 경우: 텅 빈 기존 폴더 정리 ----
        var removedDirs: List<String> = emptyList()
        val sourceRootPath = options.sourceRootPath
        if (options.deleteOriginal && options.removeEmptyDirs && counters.originalDeleted > 0 &&
            sourceRootPath != null && options.sourceRootTreeUri == null
        ) {
            val root = File(sourceRootPath)
            if (root.isDirectory) {
                removedDirs = MediaScanner.removeEmptySourceDirs(listOf(root), baseDir, destFile, logDir, warnings)
                counters.removedDirs = removedDirs.size
                reporter.setCounters(counters)
            }
        }
        report.put("removed_dirs", JSONArray(removedDirs))
        val warningArr = JSONArray()
        for (w in warnings) warningArr.put(w)
        report.put("warnings", warningArr)

        val outcome: JobOutcome
        if (cancelled) {
            report.put("status", "cancelled")
            outcome = JobOutcome(
                "cancelled",
                "중단했어요. 이미 복사+검증이 끝난 파일은 그대로 남아 있어요. (복사하던 파일은 지웠어요.)",
                null
            )
        } else {
            report.put("status", "completed")
            var msg = "선택한 항목 중 복사+검증 ${counters.verified}개를 마쳤어요."
            val extras = ArrayList<String>()
            if (counters.duplicateSkipped > 0) extras.add("이미 있어 건너뜀 ${counters.duplicateSkipped}개")
            if (counters.failed > 0) extras.add("실패 ${counters.failed}개")
            if (counters.skippedNoSpace > 0) extras.add("공간 부족으로 못 함 ${counters.skippedNoSpace}개")
            if (options.deleteOriginal && counters.originalDeleted > 0) extras.add("원본 삭제 ${counters.originalDeleted}개")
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
