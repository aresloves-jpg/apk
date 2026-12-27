package com.foldersorter.app.ui

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.foldersorter.app.core.CustomNamePrefs
import com.foldersorter.app.core.CustomSourceFolder
import com.foldersorter.app.core.CustomSourcePrefs
import com.foldersorter.app.core.CustomSources
import com.foldersorter.app.core.DestinationChoice
import com.foldersorter.app.core.Destinations
import com.foldersorter.app.core.FolderSortEngine
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.PREVIEW_MODE_SORT
import com.foldersorter.app.core.SafPrefs
import com.foldersorter.app.core.SortPreview
import com.foldersorter.app.core.StorageDrive
import com.foldersorter.app.core.StorageEvents
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.core.StorageVolumeHelper
import com.foldersorter.app.core.TreeUriInfo
import com.foldersorter.app.core.UndoEngine
import com.foldersorter.app.core.destinationPreviewText
import com.foldersorter.app.core.sanitizeFolderName
import com.foldersorter.app.core.shortenLabel
import com.foldersorter.app.databinding.FragmentSortBinding
import com.google.android.material.chip.Chip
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

    private var dest: DestinationChoice = Destinations.inPlace()
    private var storagePanel: StoragePanel? = null
    private var pendingSafDrive: StorageDrive? = null

    // v1.2.0: 만들 폴더 이름 + 직접 추가한 대상 폴더
    private var customFolderName: String = ""
    private var customSources: List<CustomSourceFolder> = emptyList()

    private val safTreeLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (!isAdded) return@registerForActivityResult
        val ctx = requireContext()
        val uri = res.data?.data
        val drive = pendingSafDrive
        pendingSafDrive = null
        if (res.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        val saved = SafPrefs.remember(ctx, uri)
        if (saved == null) {
            ctx.toast("권한을 저장하지 못했어요. 다시 시도해 주세요.")
            return@registerForActivityResult
        }
        val choice = Destinations.saf(
            saved.uri,
            null,
            if (drive != null) Destinations.PRESET_EXT_ROOT else Destinations.PRESET_CUSTOM,
            scanDrives()
        )
        chooseDest(choice)
        ctx.toast("저장 위치로 골랐어요: ${choice.label}")
    }

    /** "대상 폴더 직접 추가 → 🔌 외장하드/SAF 폴더 추가" 결과 */
    private val safTargetLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (!isAdded) return@registerForActivityResult
        val ctx = requireContext()
        val uri = res.data?.data
        if (res.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        val saved = SafPrefs.remember(ctx, uri)
        if (saved == null) {
            ctx.toast("폴더 권한을 저장하지 못했어요. 다시 시도해 주세요.")
            return@registerForActivityResult
        }
        val folder = CustomSources.safSource(saved.uri, scanDrives())
        addCustomSource(folder)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSortBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        baseDir = StorageUtil.primaryRoot()
        logDir = LogStore.logDir(requireContext())

        customFolderName = CustomNamePrefs.get(requireContext(), CustomNamePrefs.KEY_SORT)
        customSources = CustomSourcePrefs.all(requireContext())

        binding.chkDownload.isChecked = true
        binding.btnPreview.setOnClickListener { runPreview() }
        binding.btnRun.setOnClickListener { confirmRun() }
        binding.btnUndoLatest.setOnClickListener { undoLatest() }
        binding.btnAddTargetInternal.setOnClickListener { pickCustomTargetFile() }
        binding.btnAddTargetSaf.setOnClickListener { launchSafTargetPicker() }
        renderCustomTargets()

        storagePanel = StoragePanel(
            fragment = this,
            host = binding.storagePanelHost,
            currentProvider = { dest },
            presetsProvider = { drives, saved, persisted -> buildDestPresets(drives, saved, persisted) },
            onChoose = { chooseDest(it) },
            onTapInternal = { chooseDest(Destinations.inPlace()) },
            onTapExternal = { drive -> onExternalDriveTap(drive) },
            onPickFile = { pickDestFile() },
            onPickSaf = { drive -> launchSafPicker(drive) },
            emptyCurrentText = "원래 폴더별로 정리해요.",
            customNameProvider = { customFolderName },
            onCustomNameChanged = { raw -> onCustomFolderNameChanged(raw) },
            previewProvider = { raw -> buildDestPreview(raw) }
        )
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                StorageEvents.version.collect { storagePanel?.refresh() }
            }
        }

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
        storagePanel = null
        _binding = null
    }

    // ------------------------------------------------------------------
    //  직접 추가한 대상 폴더
    // ------------------------------------------------------------------

    private fun renderCustomTargets() {
        val b = _binding ?: return
        val ctx = context ?: return
        b.customTargetChips.removeAllViews()
        for (src in customSources) {
            val chip = Chip(ctx).apply {
                text = shortenLabel(src.label, 40)
                textSize = 12.5f
                chipMinHeight = ctx.dp(42).toFloat()
                isCheckable = false
                isCloseIconVisible = true
                closeIconContentDescription = "${src.label} 빼기"
                setOnCloseIconClickListener { removeCustomSource(src) }
            }
            b.customTargetChips.addView(chip)
        }
        b.customTargetEmpty.visibility = if (customSources.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun pickCustomTargetFile() {
        FolderPicker.show(requireContext(), baseDir, "정리할 대상 폴더 선택") { dir ->
            addCustomSource(CustomSources.fileSource(dir, scanDrives()))
        }
    }

    private fun launchSafTargetPicker() {
        try {
            safTargetLauncher.launch(StorageVolumeHelper.openTreeIntent(requireContext(), null))
        } catch (_: Exception) {
            requireContext().toast("폴더 선택 화면을 열 수 없어요.")
        }
    }

    private fun addCustomSource(src: CustomSourceFolder) {
        if (!isAdded) return
        if (customSources.any { it.key == src.key }) {
            requireContext().toast("이미 추가한 폴더예요: ${src.label}")
            return
        }
        customSources = CustomSourcePrefs.add(requireContext(), src)
        renderCustomTargets()
        onTargetsChanged()
        requireContext().toast("대상 폴더에 추가했어요: ${src.label}")
    }

    private fun removeCustomSource(src: CustomSourceFolder) {
        if (!isAdded) return
        customSources = CustomSourcePrefs.remove(requireContext(), src.key)
        renderCustomTargets()
        onTargetsChanged()
    }

    private fun onTargetsChanged() {
        lastPreview = null
        if (_binding?.resultCard?.visibility == View.VISIBLE) {
            showResult("정리할 대상 폴더가 바뀌었어요. [미리보기]를 다시 눌러 주세요.")
        }
    }

    private fun onCustomFolderNameChanged(raw: String) {
        customFolderName = raw
        context?.let { CustomNamePrefs.set(it, CustomNamePrefs.KEY_SORT, raw) }
        lastPreview = null
        if (_binding?.resultCard?.visibility == View.VISIBLE) {
            showResult("만들 폴더 이름이 바뀌었어요. [미리보기]를 다시 눌러 주세요.")
        }
    }

    private fun buildDestPreview(raw: String): String {
        val base = if (dest.kind == Destinations.KIND_INPLACE) "원래 폴더 안" else dest.label
        return destinationPreviewText(base, raw, PREVIEW_MODE_SORT)
    }

    // ------------------------------------------------------------------
    //  저장 위치
    // ------------------------------------------------------------------

    private fun scanDrives(): List<StorageDrive> = try {
        StorageVolumeHelper.scan(requireContext())
    } catch (_: Exception) {
        emptyList()
    }

    private fun chooseDest(choice: DestinationChoice) {
        dest = choice
        lastPreview = null
        storagePanel?.refresh()
        if (_binding?.resultText != null && _binding?.resultCard?.visibility == View.VISIBLE) {
            showResult("저장 위치를 바꿨어요. [미리보기]를 다시 눌러 주세요.")
        }
    }

    private fun pickDestFile() {
        val start = Destinations.filePathOf(dest) ?: baseDir
        FolderPicker.show(requireContext(), start, "저장 위치 선택") { dir ->
            chooseDest(Destinations.file(dir.absolutePath, Destinations.PRESET_CUSTOM, scanDrives()))
        }
    }

    private fun launchSafPicker(drive: StorageDrive?) {
        pendingSafDrive = drive
        try {
            safTreeLauncher.launch(StorageVolumeHelper.openTreeIntent(requireContext(), drive))
        } catch (_: Exception) {
            pendingSafDrive = null
            requireContext().toast("폴더 선택 화면을 열 수 없어요.")
        }
    }

    private fun onExternalDriveTap(drive: StorageDrive) {
        if (!isAdded) return
        val ctx = requireContext()
        if (!drive.mounted) {
            ctx.toast("연결 안 됨 상태예요. 케이블을 확인하고 [외장하드 다시 찾기]를 눌러 주세요.")
            return
        }
        val saved = SafPrefs.findForVolume(ctx, drive.volumeId)
        if (saved != null && SafPrefs.hasPersisted(ctx, saved.uri)) {
            val choice = Destinations.saf(saved.uri, null, Destinations.PRESET_EXT_ROOT, scanDrives())
            chooseDest(choice)
            ctx.toast("${drive.name}을(를) 저장 위치로 골랐어요.")
        } else {
            launchSafPicker(drive)
        }
    }

    private fun buildDestPresets(
        drives: List<StorageDrive>,
        saved: List<SafPrefs.SavedTree>,
        persisted: Set<String>
    ): List<StoragePanel.QuickPreset> {
        val out = ArrayList<StoragePanel.QuickPreset>()
        val inPlace = Destinations.inPlace()
        out.add(StoragePanel.QuickPreset("원래 폴더별 정리 (기본)", Destinations.same(dest, inPlace)) { chooseDest(inPlace) })
        val organized = Destinations.file(File(baseDir, Destinations.ORGANIZED_DIR).absolutePath, Destinations.PRESET_ORGANIZED, drives)
        out.add(StoragePanel.QuickPreset("내장 · 정리됨", Destinations.same(dest, organized)) { chooseDest(organized) })
        StoragePanel.addExternalPresets(out, dest, drives, saved, persisted) { chooseDest(it) }
        return out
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
        val custom = customSources.toList()
        if (!download && !kakao && !screenshots && custom.isEmpty()) {
            showResult("정리할 폴더를 하나 이상 골라 주세요. (위의 기본 폴더를 체크하거나 '대상 폴더 직접 추가'로 폴더를 추가해 주세요.)")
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
        val d = dest
        val customName = sanitizeFolderName(customFolderName)
        val destRoot = if (d.kind == Destinations.KIND_FILE) Destinations.filePathOf(d) else null
        val destTree = if (d.kind == Destinations.KIND_SAF) d.treeUri else null
        val destSubDir = if (d.kind == Destinations.KIND_SAF) d.subDir else null
        if (d.kind == Destinations.KIND_FILE && destRoot == null) {
            showResult("저장 위치를 다시 골라 주세요.")
            return
        }
        if (d.kind == Destinations.KIND_SAF && destTree.isNullOrBlank()) {
            showResult("저장 위치를 다시 골라 주세요.")
            return
        }
        val destLabel = when {
            d.kind == Destinations.KIND_INPLACE -> if (customName.isNotEmpty()) "원래 폴더 안 › $customName" else null
            else -> Destinations.effectiveLabel(d, customFolderName)
        }
        lastPreview = null
        showResult("미리보기 중…")
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) {
                FolderSortEngine.preview(
                    baseDir, logDir, download, kakao, screenshots, days,
                    destRoot = destRoot,
                    destTreeUri = destTree,
                    destLabel = destLabel,
                    customSources = custom,
                    destSubDir = destSubDir,
                    customFolderName = customName,
                    context = appCtx
                )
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
        val destLine = when {
            p.isSafDest && p.hasSafSource ->
                "→ ${p.destLabel ?: "외장하드"} (복사+검증 · SAF 대상 원본은 검증 후 삭제)"
            p.isSafDest -> "→ ${p.destLabel ?: "외장하드"} (복사+검증 · 원본 그대로)"
            p.hasSafSource -> "→ ${p.destLabel ?: "원래 폴더 안"} (복사+검증 후 원본 삭제)"
            p.destRootPath != null || p.destLabel != null -> "→ ${p.destLabel ?: p.destRootPath}"
            else -> "→ 원래 폴더별로 정리"
        }
        val howLine = when {
            p.usesSafCopy -> "외장하드/SAF(복사+검증)로 정리할까요?"
            else -> "종류별 폴더로 옮길까요?"
        }
        val tail = when {
            p.hasSafSource ->
                "외장하드·SAF 대상 폴더는 복사+검증을 통과한 뒤 원본을 지워 이동해요. 되돌리기 기록은 남지 않아요."
            p.isSafDest -> "원본 파일은 그대로 두고, 되돌리기 기록은 남지 않아요."
            else -> "되돌리기 기록을 남기니 기록 탭에서 되돌릴 수 있어요."
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("정리 실행")
            .setMessage(
                "파일 ${p.totalMoves}개 (${Formatting.formatSize(p.totalBytes)})를\n$destLine\n$howLine\n\n$tail"
            )
            .setNegativeButton("취소", null)
            .setPositiveButton(if (p.usesSafCopy) "복사+정리" else "옮기기") { _, _ -> executeSort(p) }
            .show()
    }

    private fun executeSort(preview: SortPreview) {
        binding.btnPreview.isEnabled = false
        binding.btnRun.isEnabled = false
        binding.btnUndoLatest.isEnabled = false
        showResult(if (preview.usesSafCopy) "외장하드/SAF로 복사+검증하는 중…" else "정리하는 중…")
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                FolderSortEngine.execute(preview, baseDir, logDir, context = appCtx)
            }
            if (!isAdded) return@launch
            binding.btnPreview.isEnabled = true
            binding.btnRun.isEnabled = true
            binding.btnUndoLatest.isEnabled = true
            lastPreview = null
            val sb = StringBuilder()
            if (r.ok) {
                when {
                    preview.isSafDest && preview.hasSafSource ->
                        sb.append("✅ 파일 ${r.moved}개를 복사+검증해서 ${preview.destLabel ?: "외장하드"}에 저장했어요. (SAF 대상 원본 ${r.safSourceDeleted}개 삭제)")
                    preview.isSafDest ->
                        sb.append("✅ 파일 ${r.moved}개를 복사+검증해서 ${preview.destLabel ?: "외장하드"}에 저장했어요. (원본 그대로)")
                    preview.hasSafSource ->
                        sb.append("✅ 파일 ${r.moved}개를 정리했어요. (외장하드/SAF 대상은 복사+검증 후 원본 ${r.safSourceDeleted}개 삭제)")
                    else ->
                        sb.append("✅ 파일 ${r.moved}개를 정리했어요.")
                }
            } else {
                sb.append("⚠️ ").append(r.error ?: "일부 파일을 옮기지 못했어요.").append(" (처리한 파일 ${r.moved}개)")
            }
            if (r.duplicateSkipped > 0) sb.append("\n이미 있어 건너뜀: ${r.duplicateSkipped}개")
            if (r.safSourceDeleteFailed > 0) sb.append("\n원본을 지우지 못한 파일: ${r.safSourceDeleteFailed}개 (복사본은 저장됐어요)")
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
