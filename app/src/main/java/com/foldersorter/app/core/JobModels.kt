package com.foldersorter.app.core

data class JobState(
    val kind: String,               // "video" | "selective" | "undo"
    val status: String,             // "running" | "done" | "failed" | "cancelled"
    val step: String = "준비 중...",
    val message: String = "",
    val error: String? = null,
    val currentFile: String = "",
    val currentIndex: Int = 0,
    val doneFiles: Int = 0,
    val totalCount: Int = 0,
    val totalBytes: Long = 0,
    val doneBytes: Long = 0,
    val plannedBytes: Long = 0,
    val copied: Int = 0,
    val verified: Int = 0,
    val moved: Int = 0,
    val duplicateSkipped: Int = 0,
    val failed: Int = 0,
    val skippedNoSpace: Int = 0,
    val originalDeleted: Int = 0,
    val removedDirs: Int = 0,
    val cancelled: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    val cancelRequested: Boolean = false
) {
    val isRunning: Boolean get() = status == "running"
    val percent: Int
        get() = when {
            totalBytes > 0 -> ((doneBytes.coerceAtMost(totalBytes)) * 100L / totalBytes).toInt().coerceIn(0, 100)
            totalCount > 0 -> (doneFiles * 100 / totalCount).coerceIn(0, 100)
            else -> 0
        }
}

data class JobCounters(
    var copied: Int = 0,
    var verified: Int = 0,
    var moved: Int = 0,
    var duplicateSkipped: Int = 0,
    var failed: Int = 0,
    var skippedNoSpace: Int = 0,
    var originalDeleted: Int = 0,
    var removedDirs: Int = 0,
    var cancelled: Int = 0,
    var bytesCopied: Long = 0L,
    var bytesMoved: Long = 0L
)

data class JobOutcome(
    val status: String,       // "completed" | "cancelled" | "failed"
    val message: String,
    val error: String? = null
)

/** 작업 엔진이 진행 상황을 보고하는 통로 */
interface JobReporter {
    fun isCancelled(): Boolean
    fun setStep(step: String)
    fun setCurrent(index: Int, fileName: String, size: Long)
    fun addCurrentProgress(bytes: Long)
    fun setCurrentProgress(progress: Long)
    fun finishCurrent(size: Long)
    fun setCounters(counters: JobCounters)
    fun setError(message: String?)
}
