package com.foldersorter.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * 사용자가 한 번 허용한 SAF 폴더(트리) 권한을 기기에 기억합니다.
 * 다음에 앱을 열어도 외장하드 권한을 다시 고르지 않아도 됩니다.
 */
object SafPrefs {
    private const val PREFS = "folder_sorter_saf"
    private const val KEY_TREES = "trees"

    data class SavedTree(
        val uri: String,
        val volumeId: String?,
        val label: String,
        val savedAt: Long
    ) {
        val isExternal: Boolean get() = TreeUriInfo.isExternalTree(uri)
    }

    /** SAF 트리 권한을 앱을 다시 켜도 유지되도록 저장합니다. */
    fun persistPermission(context: Context, uri: Uri): Boolean {
        val full = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(uri, full)
            return true
        } catch (_: Exception) {
        }
        return try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 권한을 저장하고 목록에 기억합니다. 권한이 없으면 null. */
    fun remember(context: Context, uri: Uri): SavedTree? {
        val uriStr = uri.toString()
        persistPermission(context, uri)
        if (!hasPersisted(context, uriStr)) return null
        val tree = SavedTree(
            uri = uriStr,
            volumeId = TreeUriInfo.volumeIdOf(uriStr),
            label = TreeUriInfo.friendlyLabel(uriStr),
            savedAt = System.currentTimeMillis()
        )
        val rest = all(context).filter { it.uri != uriStr }
        save(context, rest + tree)
        return tree
    }

    fun all(context: Context): List<SavedTree> {
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TREES, null)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<SavedTree>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = o.optString("uri", "")
                if (uri.isEmpty()) continue
                out.add(
                    SavedTree(
                        uri = uri,
                        volumeId = o.optString("volumeId", "").takeIf { it.isNotEmpty() && it != "null" },
                        label = o.optString("label", ""),
                        savedAt = o.optLong("savedAt", 0L)
                    )
                )
            }
            out.sortedByDescending { it.savedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, trees: List<SavedTree>) {
        try {
            val arr = JSONArray()
            for (t in trees) {
                arr.put(
                    JSONObject().apply {
                        put("uri", t.uri)
                        put("volumeId", t.volumeId ?: "")
                        put("label", t.label)
                        put("savedAt", t.savedAt)
                    }
                )
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TREES, arr.toString())
                .apply()
        } catch (_: Exception) {
        }
    }

    fun persistedUris(context: Context): Set<String> {
        return try {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun hasPersisted(context: Context, uri: String): Boolean =
        try {
            persistedUris(context).contains(uri)
        } catch (_: Exception) {
            false
        }

    /** 이 볼륨(외장하드)에 이미 허용해 둔 트리 — 권한이 아직 살아 있는 것만 */
    fun findForVolume(context: Context, volumeId: String): SavedTree? {
        val persisted = persistedUris(context)
        return all(context).firstOrNull { t ->
            t.uri in persisted && t.volumeId != null && t.volumeId.equals(volumeId, true)
        }
    }

    fun forget(context: Context, uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        save(context, all(context).filter { it.uri != uri.toString() })
    }
}
