package com.foldersorter.app.core

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class UndoHistoryItem(
    val name: String,
    val ok: Boolean,
    val error: String? = null,
    val createdAt: String? = null,
    val undone: Boolean = false,
    val logKind: String = "sort",       // "sort" | "video_move"
    val targets: List<String> = emptyList(),
    val moveCount: Int = 0,
    val removedDirCount: Int = 0,
    val errorCount: Int = 0,
    val undoneAt: String? = null,
    val undoSummary: Map<String, Int>? = null
)

data class VideoHistoryItem(
    val name: String,
    val ok: Boolean,
    val error: String? = null,
    val createdAt: String? = null,
    val status: String = "incomplete",   // completed | cancelled | failed | incomplete
    val selective: Boolean = false,
    val jobKind: String = "video",       // video | selective
    val transferMode: String = "copy",   // move | copy
    val destDir: String? = null,
    val itemsCount: Int = 0,
    val groupBy: String? = null,
    val minMb: Int? = null,
    val sourceMode: String = "phone",
    val sourceRoot: String? = null,
    val prefixLocation: Boolean = false,
    val removedDirCount: Int = 0,
    val deleteOriginal: Boolean = false,
    val plannedCount: Int = 0,
    val plannedBytes: Long = 0L,
    val copied: Int = 0,
    val verified: Int = 0,
    val moved: Int = 0,
    val duplicateSkipped: Int = 0,
    val failed: Int = 0,
    val skippedNoSpace: Int = 0,
    val originalDeleted: Int = 0,
    val cancelled: Int = 0,
    val bytesCopied: Long = 0L,
    val bytesMoved: Long = 0L,
    val undoLog: String? = null,
    val finishedAt: String? = null
)

data class HistoryData(
    val undoLogs: List<UndoHistoryItem>,
    val videoReports: List<VideoHistoryItem>,
    val warning: String? = null
)

/** 기록(undo_*.json / video_usb_*.json) 저장 위치와 읽기 */
object LogStore {
    const val LOG_DIR_NAME = "FolderSorterLogs"

    fun logDir(context: Context): File {
        val primary = File(Environment.getExternalStorageDirectory(), "Documents/$LOG_DIR_NAME")
        try {
            if ((primary.isDirectory || primary.mkdirs()) && primary.canWrite()) {
                // 실제로 쓸 수 있는지 확인
                val probe = File(primary, ".write_test")
                return try {
                    probe.writeText("ok")
                    probe.delete()
                    primary
                } catch (_: Exception) {
                    primary
                }
            }
        } catch (_: Exception) {
        }
        val fallback = File(context.getExternalFilesDir(null) ?: context.filesDir, LOG_DIR_NAME)
        try {
            fallback.mkdirs()
        } catch (_: Exception) {
        }
        return fallback
    }

    private fun jStr(o: JSONObject, key: String): String? {
        if (!o.has(key) || o.isNull(key)) return null
        val s = o.optString(key, "")
        return s.takeIf { it.isNotEmpty() }
    }

    fun readUndo(file: File): UndoData = UndoJson.fromText(file.readText(Charsets.UTF_8))

    fun listUndoHistoryItems(logDir: File, limit: Int = 30): List<UndoHistoryItem> {
        val items = ArrayList<UndoHistoryItem>()
        val files = UndoEngine.listUndoFiles(logDir)
        for (p in files) {
            if (items.size >= limit) break
            try {
                val data = readUndo(p)
                items.add(
                    UndoHistoryItem(
                        name = p.name,
                        ok = true,
                        createdAt = data.createdAt.ifEmpty { null },
                        undone = data.status == "undone",
                        logKind = data.kind ?: "sort",
                        targets = data.targets,
                        moveCount = data.moves.size,
                        removedDirCount = data.removedDirs.size,
                        errorCount = data.errorCount,
                        undoneAt = data.undoneAt,
                        undoSummary = data.undoSummary
                    )
                )
            } catch (e: Exception) {
                items.add(
                    UndoHistoryItem(
                        name = p.name,
                        ok = false,
                        error = "기록 파일을 읽지 못했어요 (${e.message ?: e.javaClass.simpleName})"
                    )
                )
            }
        }
        return items
    }

    fun listVideoReportFiles(logDir: File): List<File> {
        return try {
            logDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("video_usb_") && it.name.endsWith(".json") }
                ?.sortedByDescending { it.name }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun listVideoHistoryItems(logDir: File, limit: Int = 30): List<VideoHistoryItem> {
        val items = ArrayList<VideoHistoryItem>()
        for (p in listVideoReportFiles(logDir)) {
            if (items.size >= limit) break
            try {
                val o = JSONObject(p.readText(Charsets.UTF_8))
                items.add(parseVideoReport(p.name, o))
            } catch (e: Exception) {
                items.add(
                    VideoHistoryItem(
                        name = p.name,
                        ok = false,
                        error = "기록 파일을 읽지 못했어요 (${e.message ?: e.javaClass.simpleName})"
                    )
                )
            }
        }
        return items
    }

    private fun parseVideoReport(name: String, o: JSONObject): VideoHistoryItem {
        val summaryObj = o.optJSONObject("summary") ?: JSONObject()
        val filesArr: JSONArray? = o.optJSONArray("files")
        val filesCount = filesArr?.length() ?: 0
        val planned = if (summaryObj.has("planned")) summaryObj.optInt("planned", filesCount) else o.optInt("planned_count", filesCount)

        var cCopied = 0
        var cVerified = 0
        var cMoved = 0
        var cDup = 0
        var cFailed = 0
        var cNoSpace = 0
        var cOrigDel = 0
        var cCancelled = 0
        var bCopied = 0L
        var bMoved = 0L
        if (filesArr != null) {
            for (i in 0 until filesArr.length()) {
                val f = filesArr.optJSONObject(i) ?: continue
                val action = f.optString("action", "")
                val size = f.optLong("size", 0L)
                if (f.optBoolean("verified", false)) cVerified++
                if (f.optBoolean("original_deleted", false)) cOrigDel++
                when (action) {
                    "copied" -> {
                        cCopied++
                        bCopied += size
                    }
                    "moved" -> {
                        cMoved++
                        bMoved += size
                    }
                    "duplicate_skipped" -> cDup++
                    "failed" -> cFailed++
                    "skipped_no_space" -> cNoSpace++
                    "cancelled" -> cCancelled++
                }
            }
        }
        fun pickInt(key: String, fallback: Int): Int =
            if (summaryObj.has(key) && !summaryObj.isNull(key)) summaryObj.optInt(key, fallback) else fallback
        fun pickLong(key: String, fallback: Long): Long =
            if (summaryObj.has(key) && !summaryObj.isNull(key)) summaryObj.optLong(key, fallback) else fallback

        val copied = pickInt("copied", cCopied)
        val verified = pickInt("verified", cVerified)
        val moved = pickInt("moved", cMoved)
        val dup = pickInt("duplicate_skipped", cDup)
        val failed = pickInt("failed", cFailed)
        val noSpace = pickInt("skipped_no_space", cNoSpace)
        val origDel = pickInt("original_deleted", cOrigDel)
        val cancelled = pickInt("cancelled", cCancelled)
        val bytesCopied = pickLong("bytes_copied", bCopied)
        val bytesMoved = pickLong("bytes_moved", bMoved)

        var status = jStr(o, "status")
        if (status == "running") status = "incomplete"
        if (status == null || status !in listOf("completed", "cancelled", "failed", "incomplete")) {
            val hadFiles = filesCount > 0 && filesCount >= planned
            status = when {
                o.optBoolean("cancelled", false) -> "cancelled"
                filesCount == 0 && planned > 0 -> "incomplete"
                hadFiles -> "completed"
                else -> "incomplete"
            }
        }
        val itemsArr = o.optJSONArray("items")
        val transfer = if (o.optString("transfer_mode", "") == "move" || o.optString("mode", "") == "move") "move" else "copy"
        val jobKind = jStr(o, "job_kind") ?: if (o.optBoolean("selective", false)) "selective" else "video"
        return VideoHistoryItem(
            name = name,
            ok = true,
            createdAt = jStr(o, "created_at"),
            status = status,
            selective = o.optBoolean("selective", false),
            jobKind = jobKind,
            transferMode = transfer,
            destDir = jStr(o, "dest_dir") ?: jStr(o, "usb_dir"),
            itemsCount = itemsArr?.length() ?: 0,
            groupBy = jStr(o, "group_by"),
            minMb = if (o.has("min_mb") && !o.isNull("min_mb")) o.optInt("min_mb", 0) else null,
            sourceMode = jStr(o, "source_mode") ?: "phone",
            sourceRoot = jStr(o, "source_root"),
            prefixLocation = o.optBoolean("prefix_location", false),
            removedDirCount = o.optJSONArray("removed_dirs")?.length() ?: 0,
            deleteOriginal = o.optBoolean("delete_original", false),
            plannedCount = planned,
            plannedBytes = o.optLong("planned_bytes", 0L),
            copied = copied,
            verified = verified,
            moved = moved,
            duplicateSkipped = dup,
            failed = failed,
            skippedNoSpace = noSpace,
            originalDeleted = origDel,
            cancelled = cancelled,
            bytesCopied = bytesCopied,
            bytesMoved = bytesMoved,
            undoLog = jStr(o, "undo_log"),
            finishedAt = jStr(o, "finished_at")
        )
    }

    fun readHistory(logDir: File, limit: Int = 30): HistoryData {
        return try {
            HistoryData(
                undoLogs = listUndoHistoryItems(logDir, limit),
                videoReports = listVideoHistoryItems(logDir, limit)
            )
        } catch (e: Exception) {
            HistoryData(emptyList(), emptyList(), "기록 폴더를 읽을 수 없어요: ${e.message}")
        }
    }
}
