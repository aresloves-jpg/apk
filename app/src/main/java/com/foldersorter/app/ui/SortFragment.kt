package com.foldersorter.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.foldersorter.app.core.FolderSortEngine
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.SortPreview
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.core.UndoEngine
import com.foldersorter.app.databinding.FragmentSortBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SortFragment : Fragment() {
    private var _binding: FragmentSortBinding? = null
    private val binding get() = _binding!!

    private lateinit var baseDir: File
    private lateinit var logDir: File
    private var lastPreview: SortPreview? = null
    private var jobBinder: JobPanelBinder? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSortBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        baseDir = StorageUtil.primaryRoot()
        logDir = LogStore.logDir(requireContext())

        binding.chkDownload.isChecked = true
        binding.btnPreview.setOnClickListener { runPreview() }
        binding.btnRun.setOnClickListener { confirmRun() }
        binding.btnUndoLatest.setOnClickListener { undoLatest() }

        jobBinder = JobPanelBinder(this, binding.root, setOf("undo")) { st ->
            val text = buildString {
                append(st.message)
                if (!st.error.isNullOrBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("⚠️ ").append(st.error)
                }
            }
            showResult(text.ifBlank { st.step })
        }
        jobBinder?.start()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun showResult(text: String) {
        val b = _binding ?: return
        b.resultCard.visibility = View.VISIBLE
        b.resultText.text = text
    }

    private fun requirePermission(): Boolean {
        if (!StorageUtil.hasAllFilesAccess(requireContext())) {
            showResult("모든 파일 접근 권한이 필요해요.\n맨 위의 [모든 파일 접근 허용 설정 열기]를 눌러 허용해 주세요.")
            return false
        }
        return true
    }

    private fun runPreview() {
        if (!requirePermission()) return
        val download = binding.chkDownload.isChecked
        val kakao = binding.chkKakao.isChecked
        val screenshots = binding.chkScreenshots.isChecked
        if (!download && !kakao && !screenshots) {
            showResult("정리할 폴더를 하나 이상 골라 주세요.")
            return
        }
        if (screenshots) {
            val raw = binding.daysInput.text.toString().trim().toIntOrNull()
            if (raw == null || raw < 1 || raw > FolderSortEngine.MAX_SCREENSHOT_DAYS) {
                showResult("스크린샷 기준 일 수는 1 ~ ${FolderSortEngine.MAX_SCREENSHOT_DAYS} 사이로 넣어 주세요.")
                return
            }
        }
        val days = binding.daysInput.text.toString().trim().toIntOrNull()
            ?.coerceIn(1, FolderSortEngine.MAX_SCREENSHOT_DAYS) ?: FolderSortEngine.DEFAULT_SCREENSHOT_DAYS
        lastPreview = null
        showResult("미리보기 중…")
        viewLifecycleOwner.lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) {
                FolderSortEngine.preview(baseDir, logDir, download, kakao, screenshots, days)
            }
            if (!isAdded) return@launch
            lastPreview = p
            showResult(FolderSortEngine.summaryText(p))
        }
    }

    private fun confirmRun() {
        if (!requirePermission()) return
        val p = lastPreview
        if (p == null) {
            showResult("먼저 [미리보기]를 눌러 확인해 주세요.")
            return
        }
        if (!p.ok) {
            showResult(p.error ?: "미리보기를 다시 해 주세요.")
            return
        }
        if (p.totalMoves == 0) {
            showResult("옮길 파일이 없어요. 이미 깔끔해요!")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("정리 실행")
            .setMessage(
                "파일 ${p.totalMoves}개 (${Formatting.formatSize(p.totalBytes)})를 종류별 폴더로 옮길까요?\n\n" +
                    "되돌리기 기록을 남기니 기록 탭에서 되돌릴 수 있어요."
            )
            .setNegativeButton("취소", null)
            .setPositiveButton("옮기기") { _, _ -> executeSort(p) }
            .show()
    }

    private fun executeSort(preview: SortPreview) {
        binding.btnPreview.isEnabled = false
        binding.btnRun.isEnabled = false
        binding.btnUndoLatest.isEnabled = false
        showResult("정리하는 중…")
        viewLifecycleOwner.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                FolderSortEngine.execute(preview, baseDir, logDir)
            }
            if (!isAdded) return@launch
            binding.btnPreview.isEnabled = true
            binding.btnRun.isEnabled = true
            binding.btnUndoLatest.isEnabled = true
            lastPreview = null
            val sb = StringBuilder()
            if (r.ok) {
                sb.append("✅ 파일 ${r.moved}개를 정리했어요.")
            } else {
                sb.append("⚠️ ").append(r.error ?: "일부 파일을 옮기지 못했어요.").append(" (옮긴 파일 ${r.moved}개)")
            }
            if (r.undoLogName != null) sb.append("\n되돌리기 기록: ").append(r.undoLogName)
            if (r.errors.isNotEmpty()) {
                sb.append("\n\n오류:\n")
                r.errors.take(20).forEach { sb.append("· ").append(it).append("\n") }
                if (r.errors.size > 20) sb.append("· … 외 ${r.errors.size - 20}개")
            }
            showResult(sb.toString().trimEnd())
        }
    }

    private fun undoLatest() {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!requirePermission()) return
        val latest = UndoEngine.latestUndoFile(logDir)
        if (latest == null) {
            showResult("되돌릴 정리 기록이 없어요. 먼저 [정리 실행]을 해 주세요.")
            return
        }
        val count = UndoEngine.peekMoveCount(logDir, latest.name)
        val started = JobCenter.start(requireContext(), "undo", count, 0L) { reporter ->
            UndoEngine.runJob(logDir, latest.name, reporter)
        }
        if (!started) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
        }
    }
}
