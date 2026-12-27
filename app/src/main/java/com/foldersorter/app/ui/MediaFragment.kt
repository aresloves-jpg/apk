package com.foldersorter.app.ui

import android.app.Activity
import android.net.Uri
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
import com.foldersorter.app.R
import com.foldersorter.app.core.CustomNamePrefs
import com.foldersorter.app.core.DestinationChoice
import com.foldersorter.app.core.Destinations
import com.foldersorter.app.core.Fat32
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.Grouping
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.MediaScanner
import com.foldersorter.app.core.MediaSorter
import com.foldersorter.app.core.MediaSourcePrefs
import com.foldersorter.app.core.PREVIEW_MODE_MEDIA
import com.foldersorter.app.core.SafOps
import com.foldersorter.app.core.SafPrefs
import com.foldersorter.app.core.ScanResult
import com.foldersorter.app.core.StorageDrive
import com.foldersorter.app.core.StorageEvents
import com.foldersorter.app.core.StorageLabels
import com.foldersorter.app.core.StorageMath
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.core.StorageVolumeHelper
import com.foldersorter.app.core.TreeUriInfo
import com.foldersorter.app.core.VideoOptions
import com.foldersorter.app.core.destinationPreviewText
import com.foldersorter.app.core.mediaGroupExample
import com.foldersorter.app.core.sanitizeFolderName
import com.foldersorter.app.databinding.FragmentMediaBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MediaFragment : Fragment() {
    private enum class RefType { NONE, FILE, SAF }

    private var _binding: FragmentMediaBinding? = null
    private val binding get() = _binding!!

    private lateinit var baseDir: File
    private lateinit var logDir: File

    private var initializing = true
    private var sourceRefType = RefType.NONE
    private var sourcePath: String? = null
    private var sourceTreeUri: String? = null
    private var sourceDisplayName: String? = null

    private var dest: DestinationChoice? = null
    private var storagePanel: StoragePanel? = null
    private var pendingSafDrive: StorageDrive? = null

    private var minMb = 0
    private var groupBy = Grouping.GROUP_DEFAULT
    private var transferMode = "move"

    // v1.2.0: 만들 폴더 이름 (탭마다 따로 기억)
    private var customFolderName = ""

    private var lastScan: ScanResult? = null
    private var lastScanKey: String? = null
    private var jobBinder: JobPanelBinder? = null

    private val safSourcePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && isAdded) {
            val ctx = requireContext()
            val saved = SafPrefs.remember(ctx, uri)
            if (saved == null) {
                ctx.toast("폴더 권한을 저장하지 못했어요. 다시 시도해 주세요.")
                return@registerForActivityResult
            }
            sourceRefType = RefType.SAF
            sourcePath = null
            sourceTreeUri = saved.uri
            sourceDisplayName = TreeUriInfo.friendlyLabel(saved.uri, scanDrives())
            persistSource()
            if (binding.sourceModeGroup.checkedRadioButtonId != R.id.rbSafSource) {
                binding.sourceModeGroup.check(R.id.rbSafSource)
            }
            updateSourceUi()
            updateModeUi()
            updateDestUi()
            invalidatePreview()
        }
    }

    /** 외장하드 터치(볼륨 전용 선택기)와 [폴더 직접 선택 (SAF)] 모두 이 결과를 받습니다. */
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
        val drives = scanDrives()
        val choice = Destinations.saf(
            saved.uri,
            null,
            if (drive != null) Destinations.PRESET_EXT_ROOT else Destinations.PRESET_CUSTOM,
            drives
        )
        chooseDest(choice)
        ctx.toast("저장 위치로 골랐어요: ${choice.label}")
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
        binding.transferModeGroup.check(R.id.rbMove)
        binding.minSizeChips.check(R.id.chipMin0)
        binding.groupChips.check(R.id.chipGroupMonth)
        binding.chkIncludeVideos.isChecked = true
        binding.chkIncludePhotos.isChecked = true
        binding.chkRemoveEmpty.isChecked = true
        binding.chkDeleteOriginal.isChecked = false
        binding.chkPrefixLocation.isChecked = false
        dest = organizedDestChoice()
        minMb = 0
        groupBy = Grouping.GROUP_DEFAULT
        transferMode = "move"
        customFolderName = CustomNamePrefs.get(requireContext(), CustomNamePrefs.KEY_MEDIA)
        restoreSourceSelection()
        if (dest?.preset == Destinations.PRESET_ORGANIZED) dest = organizedDestChoice()
        initializing = false

        binding.sourceModeGroup.setOnCheckedChangeListener { _, id -> onSourceModeChanged(id) }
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
            pickSourceFile()
        }
        binding.btnPickSourceSaf.setOnClickListener { safSourcePicker.launch(null) }
        binding.btnSourceUsbPending.setOnClickListener {
            val pending = File(File(baseDir, "Movies"), Destinations.USB_PENDING_DIR)
            sourceRefType = RefType.FILE
            sourcePath = pending.absolutePath
            sourceTreeUri = null
            sourceDisplayName = pending.name
            persistSource()
            if (binding.sourceModeGroup.checkedRadioButtonId != R.id.rbCustomSource) {
                binding.sourceModeGroup.check(R.id.rbCustomSource)
            }
            updateSourceUi()
            updateModeUi()
            updateDestUi()
            invalidatePreview()
        }

        binding.btnVideoPreview.setOnClickListener { runPreview() }
        binding.btnVideoRun.setOnClickListener { confirmRun() }

        // 저장 위치 선택 카드 (감지된 저장소 · 외장하드 한 번에 연결 · 만들 폴더 이름 · 도움말)
        storagePanel = StoragePanel(
            fragment = this,
            host = binding.storagePanelHost,
            currentProvider = { currentDest() },
            presetsProvider = { drives, saved, persisted -> buildDestPresets(drives, saved, persisted) },
            onChoose = { chooseDest(it) },
            onTapInternal = { chooseDest(organizedDestChoice()) },
            onTapExternal = { drive -> onExternalDriveTap(drive) },
            onPickFile = { pickDestFile() },
            onPickSaf = { drive -> launchSafPicker(drive) },
            emptyCurrentText = "아직 저장 위치를 고르지 않았어요.",
            customNameProvider = { customFolderName },
            onCustomNameChanged = { raw -> onCustomFolderNameChanged(raw) },
            previewProvider = { raw -> buildDestPreview(raw) }
        )

        // 외장하드 꽂힘/뺌 · 다른 탭의 [외장하드 다시 찾기] 때마다 새로 그립니다.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                StorageEvents.version.collect { storagePanel?.refresh() }
            }
        }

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
        updateModeUi()
        updateDestUi()
        storagePanel?.refresh()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        storagePanel = null
        _binding = null
    }

    // ------------------------------------------------------------------
    //  저장 위치 (DestinationChoice)
    // ------------------------------------------------------------------

    private fun scanDrives(): List<StorageDrive> = try {
        StorageVolumeHelper.scan(requireContext())
    } catch (_: Exception) {
        emptyList()
    }

    private fun organizedDestChoice(): DestinationChoice =
        Destinations.file(organizedDestPath(), Destinations.PRESET_ORGANIZED, scanDrives())

    private fun currentDest(): DestinationChoice {
        val cur = dest
        if (cur != null) return cur
        val fresh = organizedDestChoice()
        dest = fresh
        return fresh
    }

    private fun chooseDest(choice: DestinationChoice) {
        dest = choice
        updateDestUi()
        updateModeUi()
        invalidatePreview()
    }

    private fun pickDestFile() {
        val start = dest?.let { Destinations.filePathOf(it)?.parentFile } ?: baseDir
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
        val cur = currentDest()
        val out = ArrayList<StoragePanel.QuickPreset>()
        val pending = Destinations.file(
            File(File(baseDir, "Movies"), Destinations.USB_PENDING_DIR).absolutePath,
            Destinations.PRESET_USB_PENDING,
            drives
        )
        out.add(StoragePanel.QuickPreset("내장 · Movies/USB백업대기", Destinations.same(cur, pending)) { chooseDest(pending) })
        val organized = organizedDestChoice()
        out.add(StoragePanel.QuickPreset("내장 · 정리됨", Destinations.same(cur, organized)) { chooseDest(organized) })
        StoragePanel.addExternalPresets(out, cur, drives, saved, persisted) { chooseDest(it) }
        return out
    }

    // ------------------------------------------------------------------
    //  상태/표시
    // ------------------------------------------------------------------

    private fun currentSourceMode(): String {
        val b = _binding ?: return "phone"
        return when (b.sourceModeGroup.checkedRadioButtonId) {
            R.id.rbCustomSource -> "root_file"
            R.id.rbSafSource -> "root_saf"
            else -> "phone"
        }
    }

    /** 앱을 다시 열어도 고른 원본 폴더를 그대로 되살립니다. */
    private fun restoreSourceSelection() {
        val ctx = context ?: return
        val saved = MediaSourcePrefs.load(ctx)
        when (saved.type) {
            MediaSourcePrefs.TYPE_FILE -> {
                val p = saved.path
                if (p != null && File(p).isDirectory) {
                    sourceRefType = RefType.FILE
                    sourcePath = p
                    sourceTreeUri = null
                    sourceDisplayName = saved.name ?: File(p).name
                    binding.sourceModeGroup.check(R.id.rbCustomSource)
                }
            }
            MediaSourcePrefs.TYPE_SAF -> {
                val t = saved.treeUri
                if (t != null && SafPrefs.hasPersisted(ctx, t)) {
                    sourceRefType = RefType.SAF
                    sourcePath = null
                    sourceTreeUri = t
                    sourceDisplayName = saved.name ?: TreeUriInfo.friendlyLabel(t, scanDrives())
                    binding.sourceModeGroup.check(R.id.rbSafSource)
                }
            }
        }
    }

    private fun persistSource() {
        val ctx = context ?: return
        when (currentSourceMode()) {
            "root_file" -> MediaSourcePrefs.save(ctx, MediaSourcePrefs.TYPE_FILE, sourcePath, null, sourceDisplayName)
            "root_saf" -> MediaSourcePrefs.save(ctx, MediaSourcePrefs.TYPE_SAF, null, sourceTreeUri, sourceDisplayName)
            else -> MediaSourcePrefs.save(ctx, MediaSourcePrefs.TYPE_PHONE, null, null, null)
        }
    }

    private fun pickSourceFile() {
        val start = sourcePath?.let { File(it) } ?: baseDir
        FolderPicker.show(requireContext(), start, "정리할 폴더 선택") { dir ->
            sourceRefType = RefType.FILE
            sourcePath = dir.absolutePath
            sourceTreeUri = null
            sourceDisplayName = dir.name
            persistSource()
            if (binding.sourceModeGroup.checkedRadioButtonId != R.id.rbCustomSource) {
                binding.sourceModeGroup.check(R.id.rbCustomSource)
            }
            updateSourceUi()
            updateModeUi()
            updateDestUi()
            invalidatePreview()
        }
    }

    private fun buildDestPreview(raw: String): String {
        val d = currentDest()
        return destinationPreviewText(
            Destinations.previewBaseLabel(d), raw, PREVIEW_MODE_MEDIA,
            mediaExample = mediaGroupExample(groupBy)
        )
    }

    private fun onCustomFolderNameChanged(raw: String) {
        customFolderName = raw
        context?.let { CustomNamePrefs.set(it, CustomNamePrefs.KEY_MEDIA, raw) }
        val had = lastScan != null
        lastScan = null
        lastScanKey = null
        _binding?.btnVideoRun?.isEnabled = false
        if (had) showResult("만들 폴더 이름이 바뀌었어요. [영상·사진 미리보기]를 다시 눌러 주세요.")
    }

    private fun organizedDestPath(): String {
        val base = if (currentSourceMode() == "root_file" && sourceRefType == RefType.FILE && sourcePath != null) {
            sourcePath!!
        } else {
            baseDir.absolutePath
        }
        return File(base, Destinations.ORGANIZED_DIR).absolutePath
    }

    private fun settingsKey(): String {
        val b = _binding ?: return ""
        val d = currentDest()
        return listOf(
            currentSourceMode(),
            sourcePath ?: "",
            sourceTreeUri ?: "",
            d.kind,
            d.path ?: "",
            d.treeUri ?: "",
            d.subDir ?: "",
            sanitizeFolderName(customFolderName),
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
        _binding?.btnVideoRun?.isEnabled = false
        updateDestInfo()
        if (had) showResult("설정이 바뀌었어요. [영상·사진 미리보기]를 다시 눌러 주세요.")
    }

    private fun updateSourceUi() {
        val b = _binding ?: return
        val mode = currentSourceMode()
        val drives = if (mode == "phone") emptyList() else scanDrives()
        b.sourcePathText.text = when (mode) {
            "root_file" -> if (sourceRefType == RefType.FILE && sourcePath != null)
                "정리할 폴더: ${StorageLabels.filePathLabel(sourcePath!!, drives)}"
            else
                "정리할 폴더: (아직 고르지 않음 — [📁 내장 폴더 선택]을 눌러 주세요)"
            "root_saf" -> if (sourceRefType == RefType.SAF && sourceTreeUri != null)
                "정리할 폴더(SAF): ${TreeUriInfo.friendlyLabel(sourceTreeUri!!, drives)}"
            else
                "정리할 폴더(SAF): (아직 고르지 않음 — [🔌 SAF / 외장하드 폴더]를 눌러 주세요)"
            else -> "정리할 폴더: 휴대폰 전체 (DCIM · Movies · Download · Pictures)"
        }
    }

    private fun updateDestUi() {
        storagePanel?.refresh()
    }

    private fun updateDestInfo() {
        storagePanel?.refresh()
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
        val destFile = Destinations.effectiveFilePath(d, customFolderName)
        val same: Boolean? = if (sourceBase != null && destFile != null) StorageMath.sameDevice(sourceBase, destFile) else null
        val moveAllowed = (mode != "root_saf") && d.kind != Destinations.KIND_SAF && same != false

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
            mode == "root_saf" && d.kind == Destinations.KIND_SAF ->
                "SAF 원본에서 SAF 저장 위치로는 한 번에 복사할 수 없어요. 둘 중 하나는 일반 폴더로 골라 주세요."
            d.kind == Destinations.KIND_SAF ->
                "외장하드·USB(SAF) 저장 위치는 '복사 + SHA-256 검증'으로 저장해요. 이름이 겹치면 건너뛰거나 _1, _2를 붙여요."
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

    private fun onSourceModeChanged(id: Int) {
        if (initializing) return
        when (id) {
            R.id.rbCustomSource -> {
                if (sourceRefType != RefType.FILE || sourcePath == null) pickSourceFile() else persistSource()
            }
            R.id.rbSafSource -> {
                if (sourceRefType != RefType.SAF || sourceTreeUri == null) safSourcePicker.launch(null) else persistSource()
            }
            else -> persistSource()
        }
        if (dest?.preset == Destinations.PRESET_ORGANIZED) dest = organizedDestChoice()
        updateSourceUi()
        updateModeUi()
        updateDestUi()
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
        val needs = currentSourceMode() != "root_saf" || currentDest().kind == Destinations.KIND_FILE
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
        if (d.kind == Destinations.KIND_INPLACE || (d.kind == Destinations.KIND_SAF && d.treeUri.isNullOrBlank())) {
            Toast.makeText(requireContext(), "저장 위치를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        val mode = currentSourceMode()
        if (mode == "root_file" && (sourceRefType != RefType.FILE || sourcePath == null)) {
            Toast.makeText(requireContext(), "정리할 내장 폴더를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (mode == "root_saf" && (sourceRefType != RefType.SAF || sourceTreeUri == null)) {
            Toast.makeText(requireContext(), "정리할 SAF / 외장하드 폴더를 먼저 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (!b.chkIncludeVideos.isChecked && !b.chkIncludePhotos.isChecked) {
            Toast.makeText(requireContext(), "'영상 포함'과 '사진 포함' 중 하나 이상을 골라 주세요.", Toast.LENGTH_SHORT).show()
            return null
        }
        // "만들 폴더 이름"까지 반영한 실제 저장 위치
        val destF = Destinations.effectiveFilePath(d, customFolderName)
        if (destF != null) {
            if (NamesCheck.isSamePath(destF.path, baseDir.path)) {
                Toast.makeText(requireContext(), "휴대폰 전체 폴더 자체에는 저장할 수 없어요. 하위 폴더나 만들 폴더 이름을 정해 주세요.", Toast.LENGTH_LONG).show()
                return null
            }
            if (mode == "root_file" && sourcePath != null && NamesCheck.isSamePath(destF.path, sourcePath!!)) {
                Toast.makeText(requireContext(), "정리할 폴더 자체에는 저장할 수 없어요. 그 안의 하위 폴더나 만들 폴더 이름을 정해 주세요.", Toast.LENGTH_LONG).show()
                return null
            }
            if (destF.path == logDir.absolutePath || destF.path.startsWith(logDir.absolutePath + "/")) {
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
            destPath = if (d.kind == Destinations.KIND_FILE) destF?.absolutePath else null,
            destTreeUri = if (d.kind == Destinations.KIND_SAF) d.treeUri else null,
            destLabel = Destinations.effectiveLabel(d, customFolderName),
            groupBy = groupBy,
            minMb = minMb,
            includeVideos = b.chkIncludeVideos.isChecked,
            includePhotos = b.chkIncludePhotos.isChecked,
            prefixLocation = b.chkPrefixLocation.isChecked,
            removeEmptyDirs = b.chkRemoveEmpty.isChecked,
            transferMode = transferMode,
            deleteOriginal = b.chkDeleteOriginal.isChecked && transferMode == "copy",
            destSubDir = if (d.kind == Destinations.KIND_SAF) Destinations.effectiveSafSubDir(d, customFolderName) else null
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
                    SafOps.scanTree(ctx, Uri.parse(opts.sourceRoot!!), opts, baseDir, logDir)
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
