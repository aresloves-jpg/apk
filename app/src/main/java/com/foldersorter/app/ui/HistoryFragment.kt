package com.foldersorter.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.foldersorter.app.R
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.HistoryData
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.UndoEngine
import com.foldersorter.app.core.UndoHistoryItem
import com.foldersorter.app.core.VideoHistoryItem
import com.foldersorter.app.databinding.FragmentHistoryBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class HistoryFragment : Fragment() {
    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private lateinit var logDir: File
    private var jobBinder: JobPanelBinder? = null
    private var loading = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        logDir = LogStore.logDir(requireContext())
        binding.btnRefreshHistory.setOnClickListener { loadHistory() }

        jobBinder = JobPanelBinder(this, binding.root, setOf("undo")) { st ->
            loadHistory()
            val msg = buildString {
                append(st.message)
                if (!st.error.isNullOrBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("⚠️ ").append(st.error)
                }
            }
            if (msg.isNotBlank()) {
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
            }
        }
        jobBinder?.start()
        loadHistory()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun loadHistory() {
        if (loading) return
        loading = true
        binding.btnRefreshHistory.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val data: HistoryData = withContext(Dispatchers.IO) {
                LogStore.readHistory(logDir, 30)
            }
            if (!isAdded) return@launch
            loading = false
            val bb = _binding ?: return@launch
            bb.btnRefreshHistory.isEnabled = true
            render(data)
        }
    }

    private fun render(data: HistoryData) {
        val b = _binding ?: return
        val ctx = requireContext()

        b.historyUndoList.removeAllViews()
        if (data.undoLogs.isEmpty()) {
            b.historyUndoList.addView(HistoryCardFactory.makeInfoBanner(ctx, "되돌릴 수 있는 정리 기록이 아직 없어요.\n[폴더 정리]나 [영상·사진] 탭에서 정리를 실행하면 기록이 여기에 쌓여요.", false), 0)
        } else {
            for (item in data.undoLogs) {
                b.historyUndoList.addView(makeUndoCard(item))
            }
        }

        b.historyVideoList.removeAllViews()
        if (data.videoReports.isEmpty()) {
            b.historyVideoList.addView(HistoryCardFactory.makeInfoBanner(ctx, "영상·사진 정리나 선택 복사 기록이 아직 없어요.", false), 0)
        } else {
            for (item in data.videoReports) {
                b.historyVideoList.addView(makeVideoCard(item))
            }
        }

        if (data.warning != null) {
            b.historyWarning.visibility = View.VISIBLE
            b.historyWarning.text = "⚠️ ${data.warning}"
        } else {
            b.historyWarning.visibility = View.GONE
        }
    }

    private fun makeUndoCard(item: UndoHistoryItem): View {
        val ctx = requireContext()
        val kindLabel = if (item.logKind == "video_move") "영상·사진 이동" else "폴더 정리"
        val title = "↩️ $kindLabel · ${Formatting.formatDateTime(item.createdAt) ?: item.name}"
        val body = StringBuilder()
        if (!item.ok) {
            body.append("⚠️ ${item.error ?: "기록 파일을 읽지 못했어요."}\n")
            body.append("파일: ${item.name}")
        } else {
            if (item.targets.isNotEmpty()) body.append("대상: ${item.targets.joinToString(", ")}\n")
            body.append("옮긴 파일 ${item.moveCount}개")
            if (item.removedDirCount > 0) body.append(" · 빈 폴더 ${item.removedDirCount}개")
            if (item.errorCount > 0) body.append(" · 오류 ${item.errorCount}개")
            body.append("\n")
            if (item.undone) {
                body.append("✅ 되돌림 완료")
                if (!item.undoneAt.isNullOrBlank()) body.append(" (${Formatting.formatDateTime(item.undoneAt)})")
                item.undoSummary?.let { s ->
                    body.append("\n복원 ${s["restored"] ?: 0}개")
                    if ((s["renamed"] ?: 0) > 0) body.append(" · 이름 바꿔 복원 ${s["renamed"]}개")
                    if ((s["missing"] ?: 0) > 0) body.append(" · 사라진 파일 ${s["missing"]}개")
                    if ((s["dirs_recreated"] ?: 0) > 0) body.append(" · 빈 폴더 ${s["dirs_recreated"]}개 다시 만듦")
                }
            } else {
                body.append("🟢 되돌릴 수 있어요")
            }
            body.append("\n파일: ${item.name}")
        }
        val actionLabel = if (item.ok && !item.undone) "↩️ 되돌리기" else null
        return HistoryCardFactory.makeCard(ctx, title, body.toString(), actionLabel) {
            if (item.ok && !item.undone) confirmUndo(item)
        }
    }

    private fun makeVideoCard(item: VideoHistoryItem): View {
        val ctx = requireContext()
        val kindLabel = if (item.selective || item.jobKind == "selective") "선택 복사" else "영상·사진 정리"
        val icon = if (item.selective || item.jobKind == "selective") "☑️" else "🎬"
        val title = "$icon $kindLabel · ${Formatting.formatDateTime(item.createdAt) ?: item.name}"
        val body = StringBuilder()
        if (!item.ok) {
            body.append("⚠️ ${item.error ?: "기록 파일을 읽지 못했어요."}\n파일: ${item.name}")
        } else {
            val statusText = when (item.status) {
                "completed" -> "✅ 완료"
                "cancelled" -> "⏹️ 중단됨"
                "failed" -> "❌ 실패"
                else -> "⚠️ 미완료"
            }
            body.append(statusText)
            if (!item.finishedAt.isNullOrBlank()) body.append(" (${Formatting.formatDateTime(item.finishedAt)})")
            body.append("\n")
            body.append("방식: ").append(if (item.transferMode == "move") "이동 (추가 공간 0)" else "복사 + SHA-256 검증").append("\n")
            item.destDir?.let { body.append("저장 위치: $it\n") }
            if (item.selective || item.jobKind == "selective") {
                if (item.itemsCount > 0) body.append("선택한 항목: ${item.itemsCount}개\n")
            }
            val parts = ArrayList<String>()
            if (item.moved > 0) parts.add("이동 ${item.moved}개")
            if (item.verified > 0) parts.add("복사+검증 ${item.verified}개")
            if (item.duplicateSkipped > 0) parts.add("이미 있어 건너뜀 ${item.duplicateSkipped}개")
            if (item.failed > 0) parts.add("실패 ${item.failed}개")
            if (item.skippedNoSpace > 0) parts.add("공간 부족 ${item.skippedNoSpace}개")
            if (item.originalDeleted > 0) parts.add("원본 삭제 ${item.originalDeleted}개")
            if (item.removedDirCount > 0) parts.add("빈 폴더 ${item.removedDirCount}개 정리")
            if (item.cancelled > 0) parts.add("중단 ${item.cancelled}개")
            if (parts.isNotEmpty()) body.append(parts.joinToString(" · ")).append("\n")
            if (item.plannedCount > 0) body.append("계획: ${item.plannedCount}개 (${Formatting.formatSize(item.plannedBytes)})")
            if (!item.undoLog.isNullOrBlank()) {
                if (item.plannedCount > 0) body.append("\n")
                body.append("되돌리기 기록: ${item.undoLog}")
            }
            body.append("\n파일: ${item.name}")
        }
        return HistoryCardFactory.makeCard(ctx, title, body.toString().trimEnd())
    }

    private fun confirmUndo(item: UndoHistoryItem) {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("되돌리기")
            .setMessage("이 기록으로 옮긴 파일 ${item.moveCount}개를 원래 자리로 되돌릴까요?\n원래 자리에 같은 이름이 있으면 _1, _2를 붙여 복원해요.")
            .setNegativeButton("취소", null)
            .setPositiveButton("되돌리기") { _, _ -> startUndo(item.name) }
            .show()
    }

    private fun startUndo(logName: String) {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        val count = UndoEngine.peekMoveCount(logDir, logName)
        val started = JobCenter.start(requireContext(), "undo", count, 0L) { reporter ->
            UndoEngine.runJob(logDir, logName, reporter)
        }
        if (!started) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
        }
    }
}
