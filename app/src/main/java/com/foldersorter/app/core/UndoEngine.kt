package com.foldersorter.app.core

import java.io.File

data class UndoResult(
    val ok: Boolean,
    val alreadyUndone: Boolean = false,
    val logName: String = "",
    val restored: Int = 0,
    val renamed: Int = 0,
    val missing: Int = 0,
    val skippedDone: Int = 0,
    val dirsRecreated: Int = 0,
    val dirsFailed: Int = 0,
    val totalMoves: Int = 0,
    val errors: List<String> = emptyList(),
    val message: String = ""
)

/** undo_*.json 을 읽어 원래 자리로 되돌립니다. (sorter_app.py / folder_sorter.py 와 호환) */
object UndoEngine {
    val UNDO_LOG_RE = Regex("""^undo_\d{8}_\d{6}(_\d+)?\.json$""")

    fun listUndoFiles(logDir: File): List<File> {
        return try {
            logDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("undo_") && it.name.endsWith(".json") }
                ?.sortedByDescending { it.name }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun latestUndoFile(logDir: File): File? = listUndoFiles(logDir).firstOrNull()

    /** 되돌리기를 시작하기 전에 이동 개수만 빠르게 셉니다. (진행률 표시용) */
    fun peekMoveCount(logDir: File, logName: String?): Int {
        return try {
            val file = resolveLogFile(logDir, logName) ?: return 0
            UndoJson.fromText(file.readText(Charsets.UTF_8)).moves.size
        } catch (_: Exception) {
            0
        }
    }

    private fun resolveLogFile(logDir: File, logName: String?): File? {
        if (logName != null) {
            if (!UNDO_LOG_RE.matches(logName)) return null
            val f = File(logDir, logName)
            return if (f.isFile) f else null
        }
        return latestUndoFile(logDir)
    }

    fun runJob(logDir: File, logName: String?, reporter: JobReporter): JobOutcome {
        val res = undo(logDir, logName, reporter)
        val status = if (res.ok || res.alreadyUndone) "completed" else "failed"
        val err = if (res.ok || res.alreadyUndone) null else res.errors.firstOrNull()
        return JobOutcome(status, res.message, err)
    }

    fun undo(logDir: File, logName: String?, reporter: JobReporter? = null): UndoResult {
        if (logName != null && !UNDO_LOG_RE.matches(logName)) {
            return UndoResult(false, message = "되돌릴 기록 이름이 올바르지 않아요.")
        }
        val file: File = if (logName != null) {
            val f = File(logDir, logName)
            if (!f.isFile) return UndoResult(false, message = "되돌릴 기록을 찾을 수 없어요: $logName")
            f
        } else {
            latestUndoFile(logDir) ?: return UndoResult(
                false,
                message = "되돌릴 정리 기록이 없어요. 먼저 [정리 실행] 을 해 주세요."
            )
        }
        val data: UndoData = try {
            UndoJson.fromText(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return UndoResult(false, logName = file.name, message = "기록 파일이 손상되었어요: ${file.name} (${e.message})")
        }
        if (data.status == "undone") {
            return UndoResult(
                ok = false,
                alreadyUndone = true,
                logName = file.name,
                message = "이 정리 기록은 이미 되돌렸어요. 다시 되돌릴 내용이 없어요."
            )
        }

        val moves = data.moves
        var restored = 0
        var renamed = 0
        var missing = 0
        var skippedDone = 0
        val errors = ArrayList<String>()

        // ---- 지워졌던 '텅 빈 폴더' 다시 만들기 ----
        var dirsRecreated = 0
        var dirsFailed = 0
        if (data.removedDirs.isNotEmpty()) {
            val allowedRoots = ArrayList<String>()
            data.baseDir?.takeIf { it.isNotBlank() }?.let { allowedRoots.add(File(it).absolutePath) }
            data.sourceRoot?.takeIf { it.isNotBlank() }?.let { allowedRoots.add(File(it).absolutePath) }
            for (d in data.removedDirs.reversed()) {
                if (d.isBlank()) continue
                val dAbs = File(d).absolutePath
                if (allowedRoots.isNotEmpty() && allowedRoots.none { Names.isWithin(dAbs, it) }) {
                    dirsFailed++
                    errors.add("정리 범위 밖의 폴더는 다시 만들지 않아요: $d")
                    continue
                }
                try {
                    val p = File(dAbs)
                    if (p.exists()) continue
                    if (p.mkdirs() || p.isDirectory) {
                        dirsRecreated++
                    } else {
                        dirsFailed++
                        errors.add("빈 폴더를 다시 만들지 못했어요: $d")
                    }
                } catch (e: Exception) {
                    dirsFailed++
                    errors.add("빈 폴더를 다시 만들지 못했어요: $d (${e.message})")
                }
            }
        }

        val total = moves.size
        var interrupted = false
        val reversed = moves.reversed()
        for ((i, m) in reversed.withIndex()) {
            if (reporter?.isCancelled() == true) {
                interrupted = true
                break
            }
            reporter?.setCurrent(i + 1, File(m.dst).name, 0)
            if (m.result == "restored" || m.result == "restored_renamed") {
                skippedDone++
                reporter?.finishCurrent(0)
                continue
            }
            val dst = File(m.dst)
            val src = File(m.src)
            if (!dst.exists()) {
                m.result = "missing"
                missing++
                reporter?.finishCurrent(0)
                continue
            }
            var target = src
            var collided = false
            if (src.exists()) {
                target = Names.uniqueDestination(src)
                collided = true
            }
            try {
                target.parentFile?.mkdirs()
                val mtime = dst.lastModified()
                if (!FileUtil.moveFile(dst, target)) {
                    errors.add("복원 실패: ${dst.path} → ${target.path}")
                    reporter?.finishCurrent(0)
                    continue
                }
                if (mtime > 0) {
                    try {
                        target.setLastModified(mtime)
                    } catch (_: Exception) {
                    }
                }
                m.restoredTo = target.path
                m.result = if (collided) "restored_renamed" else "restored"
                restored++
                if (collided) renamed++
            } catch (e: Exception) {
                errors.add("복원 실패: ${dst.path} → ${target.path} (${e.message})")
            }
            reporter?.finishCurrent(0)
        }

        if (interrupted) {
            errors.add("사용자가 되돌리기를 중단했어요.")
        }

        if (errors.isNotEmpty()) {
            try {
                FileUtil.writeTextAtomic(file, UndoJson.toText(data))
            } catch (_: Exception) {
            }
            val msg = "일부 항목을 되돌리지 못했어요 (복원 ${restored}개 · 빈 폴더 ${dirsRecreated}개 다시 만듦 / 오류 ${errors.size}개). " +
                "모든 파일 접근 권한을 확인한 뒤 다시 시도해 주세요."
            return UndoResult(
                ok = false,
                logName = file.name,
                restored = restored,
                renamed = renamed,
                missing = missing,
                skippedDone = skippedDone,
                dirsRecreated = dirsRecreated,
                dirsFailed = dirsFailed,
                totalMoves = total,
                errors = errors,
                message = msg
            )
        }

        data.status = "undone"
        data.undoneAt = Formatting.isoNow()
        data.undoSummary = mapOf(
            "restored" to restored,
            "renamed" to renamed,
            "missing" to missing,
            "dirs_recreated" to dirsRecreated
        )
        try {
            FileUtil.writeTextAtomic(file, UndoJson.toText(data))
        } catch (e: Exception) {
            return UndoResult(
                ok = false,
                logName = file.name,
                restored = restored,
                renamed = renamed,
                missing = missing,
                skippedDone = skippedDone,
                dirsRecreated = dirsRecreated,
                dirsFailed = dirsFailed,
                totalMoves = total,
                errors = listOf("기록 파일을 업데이트하지 못했어요: ${e.message}"),
                message = "파일은 되돌렸지만 기록을 저장하지 못했어요."
            )
        }
        var msg = "되돌리기 완료: ${restored}개 복원"
        if (dirsRecreated > 0) msg += " · 빈 폴더 ${dirsRecreated}개 다시 만듦"
        return UndoResult(
            ok = true,
            logName = file.name,
            restored = restored,
            renamed = renamed,
            missing = missing,
            skippedDone = skippedDone,
            dirsRecreated = dirsRecreated,
            dirsFailed = dirsFailed,
            totalMoves = total,
            message = msg
        )
    }
}
