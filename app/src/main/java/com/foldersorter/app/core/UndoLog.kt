package com.foldersorter.app.core

import org.json.JSONArray
import org.json.JSONObject

data class UndoMove(
    val src: String,
    val dst: String,
    val target: String,
    val category: String,
    val size: Long,
    val mtimeNs: Long,
    var result: String,
    var restoredTo: String? = null
)

data class UndoData(
    val version: Int = 1,
    var createdAt: String = Formatting.isoNow(),
    var status: String = "active",
    val kind: String? = null,          // "video_move" 또는 null(폴더 정리)
    val baseDir: String? = null,
    val sourceMode: String? = null,
    val sourceRoot: String? = null,
    val targets: List<String> = emptyList(),
    val moves: MutableList<UndoMove> = mutableListOf(),
    val removedDirs: MutableList<String> = mutableListOf(),
    var errorCount: Int = 0,
    var undoneAt: String? = null,
    var undoSummary: Map<String, Int>? = null
)

/** sorter_app.py / folder_sorter.py 와 같은 undo_*.json 형식 */
object UndoJson {
    fun toJson(data: UndoData): JSONObject {
        val obj = JSONObject()
        obj.put("version", data.version)
        obj.put("created_at", data.createdAt)
        obj.put("status", data.status)
        if (data.kind != null) obj.put("kind", data.kind)
        if (data.baseDir != null) obj.put("base_dir", data.baseDir)
        if (data.kind == "video_move") {
            obj.put("source_mode", data.sourceMode ?: "phone")
            if (data.sourceRoot != null) obj.put("source_root", data.sourceRoot) else obj.put("source_root", JSONObject.NULL)
        }
        obj.put("targets", JSONArray(data.targets))
        val arr = JSONArray()
        for (m in data.moves) {
            val o = JSONObject()
            o.put("src", m.src)
            o.put("dst", m.dst)
            o.put("target", m.target)
            o.put("category", m.category)
            o.put("size", m.size)
            o.put("mtime_ns", m.mtimeNs)
            o.put("result", m.result)
            if (m.restoredTo != null) o.put("restored_to", m.restoredTo)
            arr.put(o)
        }
        obj.put("moves", arr)
        obj.put("removed_dirs", JSONArray(data.removedDirs))
        obj.put("error_count", data.errorCount)
        if (data.undoneAt != null) obj.put("undone_at", data.undoneAt)
        if (data.undoSummary != null) {
            val s = JSONObject()
            for ((k, v) in data.undoSummary!!) s.put(k, v)
            obj.put("undo_summary", s)
        }
        return obj
    }

    fun toText(data: UndoData): String = toJson(data).toString(2)

    fun fromJson(obj: JSONObject): UndoData {
        val movesArr = obj.optJSONArray("moves") ?: throw IllegalArgumentException("moves 형식이 올바르지 않음")
        val moves = ArrayList<UndoMove>()
        for (i in 0 until movesArr.length()) {
            val o = movesArr.optJSONObject(i) ?: continue
            val src = o.optString("src", "")
            val dst = o.optString("dst", "")
            if (src.isEmpty() || dst.isEmpty()) continue
            val restoredTo = if (o.has("restored_to") && !o.isNull("restored_to")) o.optString("restored_to") else null
            moves.add(
                UndoMove(
                    src = src,
                    dst = dst,
                    target = o.optString("target", ""),
                    category = o.optString("category", ""),
                    size = o.optLong("size", 0L),
                    mtimeNs = o.optLong("mtime_ns", 0L),
                    result = o.optString("result", "moved"),
                    restoredTo = restoredTo
                )
            )
        }
        val targets = ArrayList<String>()
        val targetArr = obj.optJSONArray("targets")
        if (targetArr != null) {
            for (i in 0 until targetArr.length()) {
                val t = targetArr.optString(i, "")
                if (t.isNotEmpty()) targets.add(t)
            }
        }
        val removed = ArrayList<String>()
        val removedArr = obj.optJSONArray("removed_dirs")
        if (removedArr != null) {
            for (i in 0 until removedArr.length()) {
                val d = removedArr.optString(i, "")
                if (d.isNotEmpty()) removed.add(d)
            }
        }
        var summary: Map<String, Int>? = null
        val summaryObj = obj.optJSONObject("undo_summary")
        if (summaryObj != null) {
            val map = LinkedHashMap<String, Int>()
            val keys = summaryObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = summaryObj.optInt(k, 0)
            }
            summary = map
        }
        return UndoData(
            version = obj.optInt("version", 1),
            createdAt = obj.optString("created_at", ""),
            status = obj.optString("status", "active"),
            kind = if (obj.has("kind") && !obj.isNull("kind")) obj.optString("kind") else null,
            baseDir = if (obj.has("base_dir") && !obj.isNull("base_dir")) obj.optString("base_dir") else null,
            sourceMode = if (obj.has("source_mode") && !obj.isNull("source_mode")) obj.optString("source_mode") else null,
            sourceRoot = if (obj.has("source_root") && !obj.isNull("source_root")) obj.optString("source_root") else null,
            targets = targets,
            moves = moves,
            removedDirs = removed,
            errorCount = obj.optInt("error_count", 0),
            undoneAt = if (obj.has("undone_at") && !obj.isNull("undone_at")) obj.optString("undone_at") else null,
            undoSummary = summary
        )
    }

    fun fromText(text: String): UndoData = fromJson(JSONObject(text))
}
