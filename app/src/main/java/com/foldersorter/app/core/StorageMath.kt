package com.foldersorter.app.core

import android.system.Os
import java.io.File

/** 저장 장치 관련 계산 (여유 공간, 같은 장치 여부) */
object StorageMath {
    fun nearestExisting(dir: File): File? {
        var p: File? = dir
        while (p != null && !p.exists()) {
            p = p.parentFile
        }
        return p
    }

    fun freeBytes(dir: File): Long? {
        return try {
            val p = nearestExisting(dir) ?: return null
            p.usableSpace
        } catch (_: Exception) {
            null
        }
    }

    fun totalBytes(dir: File): Long? {
        return try {
            val p = nearestExisting(dir) ?: return null
            p.totalSpace
        } catch (_: Exception) {
            null
        }
    }

    /** 두 폴더가 같은 저장 장치(파티션)인지. 알 수 없으면 null. */
    fun sameDevice(a: File, b: File): Boolean? {
        val pa = nearestExisting(a) ?: return null
        val pb = nearestExisting(b) ?: return null
        return try {
            val da = Os.stat(pa.path).st_dev
            val db = Os.stat(pb.path).st_dev
            da == db
        } catch (_: Exception) {
            null
        }
    }
}
