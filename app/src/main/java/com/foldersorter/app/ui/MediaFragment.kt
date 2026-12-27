package com.foldersorter.app.ui

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.foldersorter.app.R
import com.foldersorter.app.core.Fat32
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.Grouping
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.MediaScanner
import com.foldersorter.app.core.MediaSorter
import com.foldersorter.app.core.SafOps
import com.foldersorter.app.core.ScanResult
import com.foldersorter.app.core.StorageMath
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.core.VideoOptions
import com.foldersorter.app.databinding.FragmentMediaBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MediaFragment : Fragment() {
    private enum class RefType { NONE, FILE, SAF }

    private data class DestRef(val type: RefType, val path: String?, val treeUri: String?, val label: String)

    private var _binding: FragmentMediaBinding? = null
    private val binding get() = _binding!!

    private lateinit var baseDir: File
    private lateinit var logDir: File

    private var initializing = true
    private var sourceRefType = RefType.NONE
    private var sourcePath: String? = null
    private var sourceTreeUri: String? = null
    private var sourceDisplayName: String? = null

    private var destKind = "organized"       // organized | usb_pending | custom
    private var customDestPath: String? = null
    private var customDestTreeUri: String? = null
    private var customDestLabel: String? = null

    private var minMb = 0
    private var groupBy = Grouping.GROUP_DEFAULT
    private var transferMode = "move"

    private var lastScan: ScanResult? = null
    private var lastScanKey: String? = null
    private var jobBinder: JobPanelBinder? = null

    private val safSourcePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && isAdded) {
            val ctx = requireContext()
            SafOps.persistPermission(ctx, uri)
            sourceRefType = RefType.SAF
            sourceTreeUri = uri.toString()
            sourceDisplayName = SafOps.treeDisplayName(ctx, uri)
            binding.rbCustomSource.isChecked = true
            updateSourceUi()
            updateModeUi()
            updateDestInfo()
            invalidatePreview()
        }
    }

    private val safDestPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && isAdded) {
            val ctx = requireContext()
            SafOps.persistPermission(ctx, uri)
            customDestTreeUri = uri.toString()
            customDestPath = null
            customDestLabel = "SAF: " + SafOps.treeDisplayName(ctx, uri)
            destKind = "custom"
            binding.destPresetGroup.check(R.id.rbDestCustom)
            updateDestUi()
            updateModeUi()
            updateDestInfo()
            invalidatePreview()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMediaBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        baseDir = StorageUtil.primaryRoot()
        logDir = LogStore.logDir(requireContext())

        initializing = true
        binding.sourceModeGroup.check(R.id.rbPhone)
        binding.destPresetGroup.check(R.id.rbDestOrganized)
        binding.transferModeGroup.check(R.id.rbMove)
        binding.minSizeChips.check(R.id.chipMin0)
        binding.groupChips.check(R.id.chipGroupMonth)
        binding.chkIncludeVideos.isChecked = true
        binding.chkIncludePhotos.isChecked = true
        binding.chkRemoveEmpty.isChecked = true
        binding.chkDeleteOriginal.isChecked = false
        binding.chkPrefixLocation.isChecked = false
        destKind = "organized"
        minMb = 0
        groupBy = Grouping.GROUP_DEFAULT
        transferMode = "move"
        initializing = false

        binding.sourceModeGroup.setOnCheckedChangeListener { _, _ -> onSourceModeChanged() }
        binding.destPresetGroup.setOnCheckedChangeListener { _, id -> onDestPresetChanged(id) }
        binding.transferModeGroup.setOnCheckedChangeListener { _, id -> onTransferModeChanged(id) }

        binding.minSizeChips.setOnCheckedStateChangeListener { _, ids ->
            val id = ids.firstOrNull() ?: R.id.chipMin0
            minMb = when (id) {
                R.id.chipMin100 -> 100
                R.id.chipMin500 -> 500
                R.id.chipMin1024 -> 1024
                R.id.chipMin4096 -> 4096
                else -> 0
            }
            if (!initializing) invalidatePreview()
        }

        binding.groupChips.setOnCheckedStateChangeListener { _, ids ->
            val id = ids.firstOrNull() ?: R.id.chipGroupMonth
            groupBy = when (id) {
                R.id.chipGroupMonthLocation -> Grouping.GROUP_MONTH_LOCATION
                R.id.chipGroupLocation -> Grouping.GROUP_LOCATION
                R.id.chipGroupYear -> Grouping.GROUP_YEAR
                R.id.chipGroupSource -> Grouping.GROUP_SOURCE
                else -> Grouping.GROUP_MONTH
            }
            binding.groupExample.text = Grouping.exampleText(groupBy)
            if (!initializing) invalidatePreview()
        }

        binding.chkIncludeVideos.setOnCheckedChangeListener { _, _ -> if (!initializing) invalidatePreview() }
        binding.chkIncludePhotos.setOnCheckedChangeListener { _, _ -> if (!initializing) invalidatePreview() }
        binding.chkPrefixLocation.setOnCheckedChangeListener { _, _ -> if (!initializing) invalidatePreview() }
        binding.chkRemoveEmpty.setOnCheckedChangeListener { _, _ -> if (!initializing) invalidatePreview() }
        binding.chkDeleteOriginal.setOnCheckedChangeListener { _, _ -> if (!initializing) invalidatePreview() }

        binding.btnPickSource.setOnClickListener {
            val start = sourcePath?.let { File(it) } ?: baseDir
            FolderPicker.show(requireContext(), start, "정리할 폴더 선택") { dir ->
                sourceRefType = RefType.FILE
                sourcePath = dir.absolutePath
                sourceTreeUri = null
                sourceDisplayName = dir.name
                binding.rbCustomSource.isChecked = true
                updateSourceUi()
                updateModeUi()
                updateDestInfo()
                invalidatePreview()
            }
        }
        binding.btnPickSourceSaf.setOnClickListener { safSourcePicker.launch(null) }
        binding.btnSourceUsbPending.setOnClickListener {
            val pending = File(File(baseDir, "Movies"), "USB백업대기")
            sourceRefType = RefType.FILE
            sourcePath = pending.absolutePath
            sourceTreeUri = null
            sourceDisplayName = pending.name
            binding.rbCustomSource.isChecked = true
            updateSourceUi()
            updateModeUi()
            updateDestInfo()
            invalidatePreview()
        }

        binding.btnPickDest.setOnClickListener {
            val start = customDestPath?.let { File(it) } ?: destPathOrNull()?.let { it.parentFile } ?: baseDir
            FolderPicker.show(requireContext(), start, "저장 위치 선택") { dir ->
                customDestPath = dir.absolutePath
                customDestTreeUri = null
                customDestLabel = null
                destKind = "custom"
                binding.destPresetGroup.check(R.id.rbDestCustom)
                updateDestUi()
                updateModeUi()
                updateDestInfo()
                invalidatePreview()
            }
        }
        binding.btnPickDestSaf.setOnClickListener { safDestPicker.launch(null) }

        binding.btnVideoPreview.setOnClickListener { runPreview() }
        binding.btnVideoRun.setOnClickListener { confirmRun() }

        jobBinder = JobPanelBinder(this, binding.root, setOf("video")) { st ->
            lastScan = null
            lastScanKey = null
            _binding?.let {
                it.btnVideoRun.isEnabled = false
                it.btnVideoPreview.isEnabled = true
            }
            val text = buildString {
                append(st.step).append(" — ").append(st.message)
                if (!st.error.isNullOrBlank()) {
                    if (isNotBlank()) append("\n")
                    append("⚠️ ").append(st.error)
                }
            }
            showResult(text)
        }
        jobBinder?.start()

        binding.groupExample.text = Grouping.exampleText(groupBy)
        binding.btnVideoRun.isEnabled = false
        updateSourceUi()
        updateDestUi()
        updateModeUi()
        updateDestInfo()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ------------------------------------------------------------------
    //  상태/표시
    // ------------------------------------------------------------------

    private fun currentSourceMode(): String {
        val b = _binding ?: return "phone"
        if (b.sourceModeGroup.checkedRadioButtonId == R.id.rbPhone) return "phone"
        return if (sourceRefType == RefType.SAF) "root_saf" else "root_file"
    }

    private fun organizedDestPath(): String {
        val base = if (currentSourceMode() == "root_file" && sourceRefType == RefType.FILE && sourcePath != null) {
            sourcePath!!
        } else {
            baseDir.absolutePath
        }
        return File(base, "정리됨").absolutePath
    }

    private fun currentDest(): DestRef {
        return when (destKind) {
            "usb_pending" -> DestRef(
                RefType.FILE,
                File(File(baseDir, "Movies"), "USB백업대기").absolutePath,
                null,
                File(File(baseDir, "Movies"), "USB백업대기").absolutePath
            )
            "custom" -> {
                if (customDestTreeUri != null) {
                    DestRef(RefType.SAF, null, customDestTreeUri, customDestLabel ?: "SAF 저장 위치")
                } else if (customDestPath != null) {
                    DestRef(RefType.FILE, customDestPath, null, customDestPath!!)
                } else {
                    DestRef(RefType.NONE, null, null, "")
                }
            }
            else -> {
                val p = organizedDestPath()
                DestRef(RefType.FILE, p, null, p)
            }
        }
    }

    private fun destPathOrNull(): File? {
        val d = currentDest()
        return if (d.type == RefType.FILE && d.path != null) File(d.path) else null
    }

    private fun settingsKey(): String {
        val b = _binding ?: return ""
        val d = currentDest()
        return listOf(
            currentSourceMode(),
            sourcePath ?: "",
            sourceTreeUri ?: "",
            d.type.name,
            d.path ?: "",
            d.treeUri ?: "",
            groupBy,
            minMb.toString(),
            b.chkIncludeVideos.isChecked.toString(),
            b.chkIncludePhotos.isChecked.toString(),
            b.chkPrefixLocation.isChecked.toString(),
            b.chkRemoveEmpty.isChecked.toString(),
            b.chkDeleteOriginal.isChecked.toString(),
            transferMode
        ).joinToString("|")
    }

    private fun showResult(text: String) {
        val b = _binding ?: return
        b.videoResultCard.visibility = View.VISIBLE
        b.videoResultText.text = text
    }

    private fun invalidatePreview() {
        val had = lastScan != null
        lastScan = null
        lastScanKey = null
        binding.btnVideoRun.isEnabled = false
        updateDestInfo()
        if (had) showResult("설정이 바뀌었어요. [영상·사진 미리보기]를 다시 눌러 주세요.")
    }

    private fun updateSourceUi() {
        val b = _binding ?: return
        val custom = b.sourceModeGroup.checkedRadioButtonId == R.id.rbCustomSource
        b.customSourceBox.visibility = if (custom) View.VISIBLE else View.GONE
        b.sourcePathText.text = when {
            !custom -> "원본: 휴대폰 전체 (DCIM · Movies · Download · Pictures)"
            sourceRefType == RefType.FILE && sourcePath != null -> "선택된 폴더: $sourcePath"
            sourceRefType == RefType.SAF && sourceTreeUri != null -> "선택된 폴더(SAF): ${sourceDisplayName ?: sourceTreeUri}"
            else -> "선택된 폴더: (아직 고르지 않음)"
        }
    }

    private fun updateDestUi() {
        val b = _binding ?: return
        val d = currentDest()
        b.destPathText.text = when (d.type) {
            RefType.NONE -> "저장 위치: (아래 [폴더 선택] 또는 [SAF(USB OTG)]를 눌러 주세요)"
            RefType.SAF -> "저장 위치(SAF): ${d.label}"
            RefType.FILE -> "저장 위치: ${d.path}"
        }
        updateDestInfo()
    }

    private fun updateDestInfo() {
        val b = _binding ?: return
        val d = currentDest()
        val scan = lastScan
        val sb = StringBuilder()
        if (d.type == RefType.FILE && d.path != null) {
            val free = StorageMath.freeBytes(File(d.path))
            sb.append("남은 공간: ").append(free?.let { Formatting.formatSize(it) } ?: "확인할 수 없음")
            if (transferMode == "move") sb.append(" · 이동 모드라 추가 공간이 필요 없어요")
            if (scan != null && scan.totalBytes > 0 && transferMode == "copy") {
                sb.append(" · 필요: ").append(Formatting.formatSize(scan.totalBytes))
            }
        } else if (d.type == RefType.SAF) {
            sb.append("SAF 저장 위치는 남은 공간 확인이 안 돼요 · 복사 전용")
        } else {
            sb.append("저장 위치를 아직 고르지 않았어요.")
        }
        b.destInfoText.text = sb.toString()
    }

    private fun updateModeUi() {
        val b = _binding ?: return
        val d = currentDest()
        val mode = currentSourceMode()
        val sourceBase: File? = when (mode) {
            "phone" -> baseDir
            "root_file" -> sourcePath?.let { File(it) }
            else -> null
        }
        val destFile = if (d.type == RefType.FILE && d.path != null) File(d.path) else null
        val same: Boolean? = if (sourceBase != null && destFile != null) StorageMath.sameDevice(sourceBase, destFile) else null
        val moveAllowed = (mode != "root_saf") && d.type != RefType.SAF && same != false

        b.rbMove.isEnabled = moveAllowed
        if (!moveAllowed && transferMode == "move") {
            transferMode = "copy"
            b.rbCopy.isChecked = true
        }
        if (b.rbMove.isChecked != (transferMode == "move")) {
            b.transferModeGroup.check(if (transferMode == "move") R.id.rbMove else R.id.rbCopy)
        }
        b.deleteOriginalCard.visibility = if (transferMode == "copy") View.VISIBLE else View.GONE
        if (transferMode != "copy") b.chkDeleteOriginal.isChecked = false
        b.btnVideoRun.text = if (transferMode == "move") "🔀 이동 시작" else "📦 복사 시작"

        val desc = when {
            d.type == RefType.NONE ->
                "저장 위치를 고르면 이동/복사 방법을 알려 드려요."
            mode == "root_saf" && d.type == RefType.SAF ->
                "SAF 원본에서 SAF 저장 위치로는 한 번에 복사할 수 없어요. 둘 중 하나는 일반 폴더로 골라 주세요."
            !moveAllowed && d.type == RefType.SAF ->
                "USB·SAF 저장 위치는 '복사 + SHA-256 검증'으로 저장해요. 이름이 겹치면 건너뛰거나 _1, _2를 붙여요."
            !moveAllowed && mode == "root_saf" ->
                "SAF로 고른 USB 원본은 '복사 + SHA-256 검증'으로 정리해요. (이동 불가)"
            !moveAllowed ->
                "저장 위치가 다른 저장 장치예요. '복사 + SHA-256 검증'으로 진행해요."
            transferMode == "move" ->
                "같은 저장 장치 안에서는 파일을 복사하지 않고 이름만 바꿔 즉시 이동해요 (추가 공간 0). 되돌리기 기록을 남겨요."
            else ->
                "복사하며 SHA-256으로 검증해요. 저장 공간이 원본만큼 더 필요해요."
        }
        b.modeDesc.text = desc
    }

    private fun onSourceModeChanged() {
        if (initializing) return
        updateSourceUi()
        updateModeUi()
        updateDestUi()
        invalidatePreview()
    }

    private fun onDestPresetChanged(id: Int) {
        if (initializing) return
        when (id) {
            R.id.rbDestUsbPending -> destKind = "usb_pending"
            R.id.rbDestCustom -> destKind = "custom"
            else -> destKind = "organized"
        }
        updateDestUi()
        updateModeUi()
        updateDestInfo()
        invalidatePreview()
    }

    private fun onTransferModeChanged(id: Int) {
        if (initializing) return
        transferMode = if (id == R.id.rbMove) "move" else "copy"
        updateModeUi()
        updateDestInfo()
        invalidatePreview()
    }

    private fun requirePermissionIfNeeded(): Boolean {
        val needs = currentSourceMode() != "root_saf" || currentDest().type == RefType.FILE
        if (needs && !StorageUtil.hasAllFilesAccess(requireContext())) {
            showResult(
                "모든 파일 접근 권한이 필요해요.\n맨 위의 [모든 파일 접근 허용 설정 열기]를 눌러 허용해 주세요.\n" +
                    "(USB 폴더는 [SAF로 고르기]로도 고를 수 있어요.)"
            )
            return false
        }
        return true
    }

    private fun buildOptions(): VideoOptions? {
        val b = _binding ?: return null
        val d = currentDest()
        if (d.type == RefType.NONE) {
            Toast.makeText(requireContext(), "저장 위치를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        val mode = currentSourceMode()
        if (mode == "root_file" && (sourceRefType != RefType.FILE || sourcePath == null)) {
            Toast.makeText(requireContext(), "정리할 폴더를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (mode == "root_saf" && (sourceRefType != RefType.SAF || sourceTreeUri == null)) {
            Toast.makeText(requireContext(), "정리할 폴더(SAF)를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (!b.chkIncludeVideos.isChecked && !b.chkIncludePhotos.isChecked) {
            Toast.makeText(requireContext(), "'영상 포함'과 '사진 포함' 중 하나 이상을 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (d.type == RefType.FILE && d.path != null) {
            val destF = File(d.path)
            if (NamesCheck.isSamePath(destF.path, baseDir.path)) {
                Toast.makeText(requireContext(), "휴대폰 전체 폴더 자체에는 저장할 수 없어요. 하위 폴더를 골라 주세요.", Toast.LENGTH_LONG).show()
                return null
            }
            if (mode == "root_file" && sourcePath != null && NamesCheck.isSamePath(destF.path, sourcePath!!)) {
                Toast.makeText(requireContext(), "정리할 폴더 자체에는 저장할 수 없어요. 그 안의 하위 폴더를 골라 주세요.", Toast.LENGTH_LONG).show()
                return null
            }
            if (d.path!! == logDir.absolutePath || d.path!!.startsWith(logDir.absolutePath + "/")) {
                Toast.makeText(requireContext(), "기록(로그) 폴더에는 저장할 수 없어요. 다른 폴더를 골라 주세요.", Toast.LENGTH_LONG).show()
                return null
            }
        }
        return VideoOptions(
            sourceMode = mode,
            sourceRoot = when (mode) {
                "phone" -> null
                "root_saf" -> sourceTreeUri
                else -> sourcePath
            },
            sourceRootName = when (mode) {
                "phone" -> "휴대폰"
                "root_saf" -> sourceDisplayName
                else -> sourcePath?.let { File(it).name }
            },
            destPath = if (d.type == RefType.FILE) d.path else null,
            destTreeUri = if (d.type == RefType.SAF) d.treeUri else null,
            destLabel = d.label,
            groupBy = groupBy,
            minMb = minMb,
            includeVideos = b.chkIncludeVideos.isChecked,
            includePhotos = b.chkIncludePhotos.isChecked,
            prefixLocation = b.chkPrefixLocation.isChecked,
            removeEmptyDirs = b.chkRemoveEmpty.isChecked,
            transferMode = transferMode,
            deleteOriginal = b.chkDeleteOriginal.isChecked && transferMode == "copy"
        )
    }

    private fun runPreview() {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요. 끝나거나 중단된 뒤에 다시 눌러 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!requirePermissionIfNeeded()) return
        val opts = buildOptions() ?: return
        val key = settingsKey()
        val b = _binding ?: return
        b.btnVideoPreview.isEnabled = false
        b.btnVideoRun.isEnabled = false
        showResult("영상·사진을 찾는 중…")
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                val ctx = requireContext().applicationContext
                if (opts.sourceMode == "root_saf") {
                    SafOps.scanTree(ctx, Uri.parse(opts.sourceTreeUri!!), opts, baseDir, logDir)
                } else {
                    MediaScanner.scan(opts, baseDir, logDir)
                }
            }
            if (!isAdded) return@launch
            val bb = _binding ?: return@launch
            bb.btnVideoPreview.isEnabled = true
            if (!res.ok) {
                lastScan = null
                lastScanKey = null
                bb.btnVideoRun.isEnabled = false
                showResult("❌ ${res.error ?: "미리보기를 하지 못했어요."}")
                return@launch
            }
            if (opts.transferMode == "move" && res.sameDevice == false) {
                lastScan = null
                lastScanKey = null
                bb.btnVideoRun.isEnabled = false
                showResult(
                    "이동(용량 안 늘어남)은 같은 저장 장치 안에서만 할 수 있어요. '복사 + SHA-256 검증'을 고르거나 같은 저장 장치 안의 폴더를 저장 위치로 골라 주세요."
                )
                return@launch
            }
            lastScan = res
            lastScanKey = key
            showResult(formatPreview(res, opts))
            val canRun = res.totalCount > 0 && !(opts.transferMode == "copy" && res.fits == false) &&
                !(opts.transferMode == "move" && res.sameDevice == false)
            bb.btnVideoRun.isEnabled = canRun
            updateDestInfo()
        }
    }

    private fun formatPreview(res: ScanResult, opts: VideoOptions): String {
        val sb = StringBuilder()
        sb.append("영상 ${res.totalVideos}개 · 사진 ${res.totalPhotos}개 · 합계 ${res.totalCount}개 (${Formatting.formatSize(res.totalBytes)})\n")
        if (res.skippedSmall > 0) {
            sb.append("최소 크기보다 작아 제외: ${res.skippedSmall}개\n")
        }
        if (res.skippedKind > 0) {
            sb.append("종류 필터로 제외: ${res.skippedKind}개\n")
        }
        sb.append("방식: ").append(if (opts.transferMode == "move") "이동 (추가 공간 0)" else "복사 + SHA-256 검증").append("\n")
        sb.append("저장 위치: ").append(opts.destLabel).append("\n")
        res.destFree?.let {
            sb.append("남은 공간: ").append(Formatting.formatSize(it))
            if (opts.transferMode == "copy") sb.append(" · 필요: ").append(Formatting.formatSize(res.totalBytes))
            sb.append("\n")
        }
        if (opts.transferMode == "copy" && res.fits == false) {
            val freeText = res.destFree?.let { Formatting.formatSize(it) } ?: "확인할 수 없음"
            sb.append("\n⚠️ 저장 공간이 부족해 시작할 수 없어요. 약 ").append(Formatting.formatSize(res.totalBytes))
                .append("를 복사하려면 공간이 더 필요한데, 이 저장 위치의 남은 공간은 ").append(freeText).append(" 뿐이에요.\n")
            sb.append("→ 휴대폰 안으로 저장한다면 '이동(용량 안 늘어남)'을 골라 보세요 — 추가 공간이 필요 없어요.\n")
        }
        if (res.fat32Files.isNotEmpty()) {
            sb.append("\n⚠️ 4GB 이상 영상·사진 ").append(res.fat32Files.size).append("개 — FAT32 USB에는 넣을 수 없어요. exFAT로 포맷한 USB를 쓰세요.\n")
            res.fat32Files.take(15).forEach { f ->
                sb.append("· ").append(f.name).append(" (").append(Formatting.formatSize(f.size)).append(") — ").append(f.displayPath).append("\n")
            }
            if (res.fat32Files.size > 15) sb.append("· … 외 ").append(res.fat32Files.size - 15).append("개\n")
        }
        if (res.groups.isNotEmpty()) {
            sb.append("\n📁 묶음 (").append(res.groups.size).append("개 폴더)\n")
            res.groups.take(12).forEach { g ->
                sb.append("· ").append(g.group).append(" — ").append(g.count).append("개 · ")
                    .append(Formatting.formatSize(g.bytes))
                if (g.samples.isNotEmpty()) sb.append(" (예: ").append(g.samples.joinToString(", ")).append(")")
                sb.append("\n")
            }
            if (res.groups.size > 12) sb.append("· … 외 ").append(res.groups.size - 12).append("개 폴더\n")
        }
        if (res.supportsEmptyCleanup) {
            if (opts.removeEmptyDirs) {
                sb.append("\n정리 후 삭제될 빈 폴더: ").append(res.emptyDirs.size).append("개\n")
            } else {
                sb.append("\n빈 폴더 정리: 꺼짐\n")
            }
        }
        if (res.missingSources.isNotEmpty()) {
            sb.append("없는 폴더: ").append(res.missingSources.joinToString(", ")).append("\n")
        }
        if (res.warnings.isNotEmpty()) {
            sb.append("\n주의:\n")
            res.warnings.take(6).forEach { sb.append("· ").append(it).append("\n") }
        }
        return sb.toString().trimEnd()
    }

    private fun confirmRun() {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!requirePermissionIfNeeded()) return
        val res = lastScan
        val key = lastScanKey
        if (res == null || key != settingsKey()) {
            lastScan = null
            lastScanKey = null
            binding.btnVideoRun.isEnabled = false
            showResult("미리보기를 먼저 해 주세요. (설정이 바뀌었으면 [영상·사진 미리보기]를 다시 누르세요.)")
            return
        }
        val opts = buildOptions() ?: return
        if (res.totalCount == 0) {
            Toast.makeText(requireContext(), "찾은 영상·사진이 없어요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (opts.transferMode == "copy" && res.fits == false) {
            Toast.makeText(requireContext(), "저장 공간이 부족해 시작할 수 없어요. '이동'을 고르거나 다른 저장 위치를 골라 주세요.", Toast.LENGTH_LONG).show()
            return
        }
        val modeText = if (opts.transferMode == "move") "이동" else "복사+검증"
        val msg = StringBuilder()
        msg.append("영상·사진 ${res.totalCount}개 (${Formatting.formatSize(res.totalBytes)})를\n${opts.destLabel} 로 $modeText 할까요?\n")
        if (res.fat32Files.isNotEmpty()) {
            msg.append("\n⚠️ 4GB 이상 파일 ${res.fat32Files.size}개는 FAT32 USB에 넣을 수 없어요(exFAT 필요).\n")
        }
        if (opts.deleteOriginal) {
            msg.append("\n⚠️ 복사+검증을 통과한 원본 파일은 삭제돼요 (되돌릴 수 없음).\n")
        }
        if (opts.transferMode == "move") {
            msg.append("\n이동 후에는 기록 탭에서 되돌릴 수 있어요.\n")
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (opts.transferMode == "move") "이동 시작" else "복사 시작")
            .setMessage(msg.toString().trimEnd())
            .setNegativeButton("취소", null)
            .setPositiveButton("시작") { _, _ -> startJob(opts, res) }
            .show()
    }

    private fun startJob(opts: VideoOptions, res: ScanResult) {
        val ctx = requireContext().applicationContext
        val started = JobCenter.start(requireContext(), "video", res.totalCount, res.totalBytes) { reporter ->
            MediaSorter.run(ctx, opts, res, baseDir, logDir, reporter)
        }
        if (!started) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        lastScan = null
        lastScanKey = null
        binding.btnVideoRun.isEnabled = false
        binding.btnVideoPreview.isEnabled = false
        showResult("작업을 시작했어요. 아래 진행 상황을 확인해 주세요.")
    }

    // 작은 이름 충돌 방지용 별칭 (Names 를 직접 쓰지 않을 때를 대비)
    private object NamesCheck {
        fun isSamePath(a: String, b: String): Boolean {
            return try {
                File(a).canonicalPath == File(b).canonicalPath
            } catch (_: Exception) {
                File(a).absolutePath == File(b).absolutePath
            }
        }
    }
}
