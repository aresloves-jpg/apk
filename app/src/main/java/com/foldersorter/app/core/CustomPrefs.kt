package com.foldersorter.app.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tab 1 에서 "대상 폴더 직접 추가" 로 추가한 폴더 목록을 기기에 기억합니다.
 * (일반 File 경로 폴더 + SAF 트리 폴더 모두 저장)
 */
object CustomSourcePrefs {
    private const val PREFS = "folder_sorter_custom_sources"
    private const val KEY_LIST = "sources"

    fun all(context: Context): List<CustomSourceFolder> {
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<CustomSourceFolder>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = o.optString("sourceKind", "")
                val location = o.optString("location", "")
                if (kind !in listOf(CustomSources.KIND_FILE, CustomSources.KIND_SAF) || location.isBlank()) continue
                val label = o.optString("label", "").ifBlank {
                    if (kind == CustomSources.KIND_SAF) TreeUriInfo.friendlyLabel(location)
                    else StorageLabels.filePathLabel(location)
                }
                val key = o.optString("key", "").ifBlank { CustomSources.keyOf(kind, location) }
                if (!seen.add(key)) continue
                out.add(CustomSourceFolder(key = key, sourceKind = kind, location = location, label = label))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(context: Context, list: List<CustomSourceFolder>) {
        try {
            val arr = JSONArray()
            for (f in list) {
                arr.put(
                    JSONObject().apply {
                        put("key", f.key)
                        put("sourceKind", f.sourceKind)
                        put("location", f.location)
                        put("label", f.label)
                    }
                )
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LIST, arr.toString()).apply()
        } catch (_: Exception) {
        }
    }

    /** 이미 있으면 맨 뒤로 옮기고, 없으면 추가해서 돌려줍니다. */
    fun add(context: Context, folder: CustomSourceFolder): List<CustomSourceFolder> {
        val cur = all(context).filter { it.key != folder.key } + folder
        save(context, cur)
        return cur
    }

    fun remove(context: Context, key: String): List<CustomSourceFolder> {
        val cur = all(context).filter { it.key != key }
        save(context, cur)
        return cur
    }
}

/** 탭별 "만들 폴더 이름 (선택)" 입력값을 기기에 기억합니다. */
object CustomNamePrefs {
    private const val PREFS = "folder_sorter_custom_names"
    const val KEY_SORT = "sort"
    const val KEY_MEDIA = "media"
    const val KEY_SELECTIVE = "selective"

    fun get(context: Context, tab: String): String = try {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name_$tab", "") ?: ""
    } catch (_: Exception) {
        ""
    }

    fun set(context: Context, tab: String, raw: String) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("name_$tab", raw).apply()
        } catch (_: Exception) {
        }
    }
}

/** 영상·사진 탭의 원본 폴더 선택을 기기에 기억합니다. */
object MediaSourcePrefs {
    private const val PREFS = "folder_sorter_media_source"
    const val TYPE_PHONE = "phone"
    const val TYPE_FILE = "file"
    const val TYPE_SAF = "saf"

    data class Saved(
        val type: String = TYPE_PHONE,
        val path: String? = null,
        val treeUri: String? = null,
        val name: String? = null
    )

    fun load(context: Context): Saved {
        val p = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (_: Exception) {
            return Saved()
        }
        val type = p.getString("type", TYPE_PHONE) ?: TYPE_PHONE
        val path = p.getString("path", null)?.takeIf { it.isNotBlank() }
        val tree = p.getString("treeUri", null)?.takeIf { it.isNotBlank() }
        val name = p.getString("name", null)?.takeIf { it.isNotBlank() }
        return when (type) {
            TYPE_FILE -> if (path != null) Saved(TYPE_FILE, path, null, name) else Saved()
            TYPE_SAF -> if (tree != null) Saved(TYPE_SAF, null, tree, name) else Saved()
            else -> Saved(TYPE_PHONE)
        }
    }

    fun save(context: Context, type: String, path: String?, treeUri: String?, name: String?) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("type", type)
                .putString("path", path ?: "")
                .putString("treeUri", treeUri ?: "")
                .putString("name", name ?: "")
                .apply()
        } catch (_: Exception) {
        }
    }
}
