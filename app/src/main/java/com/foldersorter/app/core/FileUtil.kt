package com.foldersorter.app.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileUtil {
    const val CHUNK_SIZE = 1024 * 1024

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            if (v < 16) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }

    /** 파일 SHA-256. 중단되면 null. */
    fun sha256File(
        file: File,
        isCancelled: () -> Boolean = { false },
        onChunk: ((Long) -> Unit)? = null
    ): String? {
        return FileInputStream(file).use { input ->
            sha256Stream(input, isCancelled, onChunk)
        }
    }

    /** 스트림 SHA-256. 중단되면 null. (스트림은 닫지 않음) */
    fun sha256Stream(
        input: InputStream,
        isCancelled: () -> Boolean = { false },
        onChunk: ((Long) -> Unit)? = null
    ): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_SIZE)
        while (true) {
            if (isCancelled()) return null
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            onChunk?.invoke(n.toLong())
        }
        if (isCancelled()) return null
        return hex(md.digest())
    }

    /**
     * input -> output 으로 조각씩 복사하면서 SHA-256 을 함께 계산.
     * 중단되면 null. 호출자가 스트림을 닫습니다(use 사용 권장).
     */
    fun copyAndHash(
        input: InputStream,
        output: OutputStream,
        isCancelled: () -> Boolean = { false },
        onChunk: ((Long) -> Unit)? = null
    ): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_SIZE)
        while (true) {
            if (isCancelled()) return null
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            output.write(buf, 0, n)
            onChunk?.invoke(n.toLong())
        }
        output.flush()
        try {
            if (output is FileOutputStream) output.fd.sync()
        } catch (_: IOException) {
        }
        if (isCancelled()) return null
        return hex(md.digest())
    }

    /** 같은 장치면 rename, 아니면 복사 후 원본 삭제. 성공 여부 반환. */
    fun moveFile(src: File, dst: File): Boolean {
        if (dst.exists()) return false
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return true
        try {
            Files.move(src.toPath(), dst.toPath())
            if (dst.exists() && !src.exists()) return true
        } catch (_: Exception) {
        }
        // 마지막 수단: 복사 후 삭제
        return try {
            FileInputStream(src).use { inp ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(CHUNK_SIZE)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            if (src.length() != dst.length()) {
                dst.delete()
                return false
            }
            val mtime = src.lastModified()
            src.delete()
            if (mtime > 0) dst.setLastModified(mtime)
            true
        } catch (_: Exception) {
            try {
                if (dst.exists()) dst.delete()
            } catch (_: Exception) {
            }
            false
        }
    }

    fun writeTextAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            // renameTo 가 기존 파일을 교체하지 못하는 경우 대비
            try {
                file.delete()
            } catch (_: Exception) {
            }
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /** 겹치지 않는 타임스탬프 로그 파일 경로 (undo_YYYYMMDD_HHMMSS.json 등) */
    fun makeLogPath(logDir: File, prefix: String, nowMs: Long = System.currentTimeMillis()): File {
        logDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val base = "${prefix}_$stamp"
        var candidate = File(logDir, "$base.json")
        var n = 1
        while (candidate.exists()) {
            candidate = File(logDir, "${base}_$n.json")
            n++
        }
        return candidate
    }

    fun safeLength(file: File): Long = try {
        if (file.exists()) file.length() else 0L
    } catch (_: Exception) {
        0L
    }

    fun isSymlink(file: File): Boolean {
        return try {
            Files.isSymbolicLink(file.toPath())
        } catch (_: Exception) {
            false
        }
    }

    fun lastModifiedNanos(file: File): Long {
        return try {
            Files.getLastModifiedTime(file.toPath()).to(java.util.concurrent.TimeUnit.NANOSECONDS)
        } catch (_: Exception) {
            file.lastModified() * 1_000_000L
        }
    }
}
