package com.foldersorter.app.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Fat32 {
    /** 4 GiB — FAT32 USB 에는 이 크기 이상의 파일을 넣을 수 없음 */
    const val WARN_BYTES: Long = 4L * 1024L * 1024L * 1024L

    /** 복사할 때 여유 공간 안전 여유분 16 MiB */
    const val SPACE_SAFETY_MARGIN_BYTES: Long = 16L * 1024L * 1024L

    val MESSAGE = "FAT32 USB는 4GB 초과 복사 불가 → exFAT 포맷 권장"

    fun isRisk(sizeBytes: Long): Boolean = sizeBytes >= WARN_BYTES
}

object Formatting {
    fun formatSize(numBytes: Long): String {
        val n = numBytes.toDouble()
        return when {
            n < 1024.0 -> String.format(Locale.US, "%.0f B", n)
            n < 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f KB", n / 1024.0)
            n < 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f MB", n / 1024.0 / 1024.0)
            n < 1024.0 * 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f GB", n / 1024.0 / 1024.0 / 1024.0)
            else -> String.format(Locale.US, "%.2f TB", n / 1024.0 / 1024.0 / 1024.0 / 1024.0)
        }
    }

    fun formatGb(bytes: Long): String =
        String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))

    fun mbLabel(mb: Int): String {
        if (mb >= 1024 && mb % 1024 == 0) return "${mb / 1024}GB"
        return "${mb}MB"
    }

    fun isoNow(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(nowMs))

    fun timestampCompact(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))

    fun formatDate(mtimeMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(mtimeMs))

    fun formatDateTime(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return iso.replace('T', ' ').take(16)
    }

    fun formatTimeMillis(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))
}
