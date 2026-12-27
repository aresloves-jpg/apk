package com.foldersorter.app.core

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 앱 전체에 하나뿐인 백그라운드 작업 관리자 */
object JobCenter {
    private val _state = MutableStateFlow<JobState?>(null)
    val state: StateFlow<JobState?> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var coroutineJob: Job? = null

    @Volatile
    private var running = false
    @Volatile
    private var cancelRequested = false
    @Volatile
    private var processedBytes = 0L
    @Volatile
    private var currentProgress = 0L
    @Volatile
    private var doneFiles = 0
    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    private class Reporter : JobReporter {
        override fun isCancelled(): Boolean = cancelRequested

        override fun setStep(step: String) {
            update { it.copy(step = step) }
        }

        override fun setCurrent(index: Int, fileName: String, size: Long) {
            synchronized(lock) {
                currentProgress = 0L
            }
            update {
                it.copy(
                    currentIndex = index,
                    currentFile = fileName,
                    doneBytes = processedBytes,
                    doneFiles = doneFiles
                )
            }
        }

        override fun addCurrentProgress(bytes: Long) {
            synchronized(lock) {
                currentProgress += bytes
            }
            update { it.copy(doneBytes = processedBytes + currentProgress) }
        }

        override fun setCurrentProgress(progress: Long) {
            synchronized(lock) {
                currentProgress = progress
            }
            update { it.copy(doneBytes = processedBytes + currentProgress) }
        }

        override fun finishCurrent(size: Long) {
            synchronized(lock) {
                doneFiles += 1
                if (size > 0) processedBytes += size
                currentProgress = 0L
            }
            update {
                it.copy(
                    doneFiles = doneFiles,
                    doneBytes = processedBytes,
                    currentFile = ""
                )
            }
        }

        override fun setCounters(counters: JobCounters) {
            update {
                it.copy(
                    copied = counters.copied,
                    verified = counters.verified,
                    moved = counters.moved,
                    duplicateSkipped = counters.duplicateSkipped,
                    failed = counters.failed,
                    skippedNoSpace = counters.skippedNoSpace,
                    originalDeleted = counters.originalDeleted,
                    removedDirs = counters.removedDirs,
                    cancelled = counters.cancelled
                )
            }
        }

        override fun setError(message: String?) {
            update { it.copy(error = message) }
        }
    }

    private fun update(block: (JobState) -> JobState) {
        synchronized(lock) {
            val cur = _state.value ?: return
            _state.value = block(cur)
        }
    }

    fun isRunning(): Boolean = running

    fun currentState(): JobState? = _state.value

    @SuppressLint("WakelockTimeout")
    fun start(
        context: Context,
        kind: String,
        totalCount: Int,
        totalBytes: Long,
        block: (JobReporter) -> JobOutcome
    ): Boolean {
        synchronized(lock) {
            if (running) return false
            running = true
            cancelRequested = false
            processedBytes = 0L
            currentProgress = 0L
            doneFiles = 0
            _state.value = JobState(
                kind = kind,
                status = "running",
                step = "준비 중...",
                totalCount = totalCount,
                totalBytes = totalBytes,
                startedAt = System.currentTimeMillis()
            )
        }
        try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FolderSorter:job")
            wakeLock?.acquire(12L * 60L * 60L * 1000L)
        } catch (_: Exception) {
        }

        val reporter = Reporter()
        coroutineJob = scope.launch {
            val outcome: JobOutcome = try {
                block(reporter)
            } catch (e: Exception) {
                JobOutcome(
                    status = "failed",
                    message = "작업 중 예상치 못한 문제가 생겼어요. 이미 끝난 파일은 그대로 남아 있어요.",
                    error = "${e.javaClass.simpleName}: ${e.message ?: ""}"
                )
            }
            finishJob(outcome)
        }
        return true
    }

    private fun finishJob(outcome: JobOutcome) {
        synchronized(lock) {
            val cur = _state.value
            if (cur != null) {
                val step = when (outcome.status) {
                    "completed" -> "완료"
                    "cancelled" -> "중단됨"
                    else -> "실패"
                }
                _state.value = cur.copy(
                    status = outcome.status,
                    step = step,
                    message = outcome.message,
                    error = outcome.error ?: cur.error,
                    currentFile = "",
                    doneBytes = if (outcome.status == "completed") maxOf(cur.doneBytes, cur.totalBytes) else cur.doneBytes,
                    finishedAt = System.currentTimeMillis()
                )
            }
            running = false
            cancelRequested = false
        }
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    fun cancel() {
        cancelRequested = true
        update { it.copy(cancelRequested = true) }
    }

    /** 끝난 작업의 상태를 지웁니다. */
    fun clearFinished() {
        synchronized(lock) {
            if (!running) _state.value = null
        }
    }
}
