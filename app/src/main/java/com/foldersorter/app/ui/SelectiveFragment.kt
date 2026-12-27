package com.foldersorter.app.ui

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.foldersorter.app.R
import com.foldersorter.app.core.CustomNamePrefs
import com.foldersorter.app.core.DestinationChoice
import com.foldersorter.app.core.Destinations
import com.foldersorter.app.core.Fat32
import com.foldersorter.app.core.FileUtil
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.LogStore
import com.foldersorter.app.core.MediaTypes
import com.foldersorter.app.core.Names
import com.foldersorter.app.core.PREVIEW_MODE_SELECTIVE
import com.foldersorter.app.core.SafOps
import com.foldersorter.app.core.SafPrefs
import com.foldersorter.app.core.SelectedEntry
import com.foldersorter.app.core.SelectionScan
import com.foldersorter.app.core.SelectiveCopier
import com.foldersorter.app.core.SelectiveOptions
import com.foldersorter.app.core.SelectiveSelection
import com.foldersorter.app.core.StorageDrive
import com.foldersorter.app.core.StorageEvents
import com.foldersorter.app.core.StorageMath
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.core.StorageVolumeHelper
import com.foldersorter.app.core.destinationPreviewText
import com.foldersorter.app.core.sanitizeFolderName
import com.foldersorter.app.databinding.FragmentSelectiveBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SelectiveFragment : Fragment() {
    private data class DocLevel(val uri: String, val rel: String)

    private data class SelItem(
        val entry: SelectedEntry,
        val file: File? = null,
        val doc: DocumentFile? = null
    )

    private var _binding: FragmentSelectiveBinding? = null
    private val binding get() = _binding!!

    private lateinit var baseDir: File
    private lateinit var logDir: File

    private var fileRoot: File? = null
    private var safRootTreeUri: String? = null
    private var safRootLabel: String? = null
    private var currentRelDir: String = ""
    private val safStack = ArrayList<DocLevel>()

    private var selDest: DestinationChoice? = null
    private var storagePanel: StoragePanel? = null
    private var pendingSafDrive: StorageDrive? = null
    private var customFolderName: String = ""

    private val selection = LinkedHashMap<String, SelItem>()
    private var currentRows: List<SelectiveRow> = emptyList()
    private var listingGeneration = 0
    private var adapter: SelectiveAdapter? = null
    private var jobBinder: JobPanelBinder? = null
    private val statsCache = HashMap<String, Pair<Long, Int>>()

    private val safRootPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && isAdded) {
            SafOps.persistPermission(requireContext(), uri)
            setSafRoot(uri)
        }
    }

    private val safDestLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSelectiveBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        baseDir = StorageUtil.primaryRoot()
        logDir = LogStore.logDir(requireContext())
        customFolderName = CustomNamePrefs.get(requireContext(), CustomNamePrefs.KEY_SELECTIVE)

        val adapter = SelectiveAdapter(
            onToggle = { row, checked -> onRowToggle(row, checked) },
            onOpen = { row -> openRow(row) }
        )
        this.adapter = adapter
        binding.selList.layoutManager = LinearLayoutManager(requireContext())
        binding.selList.adapter = adapter

        binding.btnSelRootUsbPending.setOnClickListener {
            setFileRoot(File(File(baseDir, "Movies"), "USB백업대기"))
        }
        binding.btnSelRootInternal.setOnClickListener { setFileRoot(baseDir) }
        binding.btnSelPickRoot.setOnClickListener {
            val start = fileRoot ?: baseDir
            FolderPicker.show(requireContext(), start, "원본 폴더 선택") { dir -> setFileRoot(dir) }
        }
        binding.btnSelPickRootSaf.setOnClickListener { safRootPicker.launch(null) }

        binding.btnSelUp.setOnClickListener { goUp() }
        binding.btnSelAll.setOnClickListener { selectAllCurrent() }
        binding.btnSelNone.setOnClickListener { clearSelection() }
        binding.btnSelRefresh.setOnClickListener { reloadListing() }

        binding.chkSelDeleteOriginal.setOnCheckedChangeListener { _, checked ->
            binding.chkSelRemoveEmpty.isEnabled = checked
            if (!checked) binding.chkSelRemoveEmpty.isChecked = false
        }
        binding.chkSelRemoveEmpty.isEnabled = false
        binding.chkSelRemoveEmpty.isChecked = false

        binding.btnSelCopy.setOnClickListener { onCopyClick() }

        storagePanel = StoragePanel(
            fragment = this,
            host = binding.storagePanelHost,
            currentProvider = { selDest },
            presetsProvider = { drives, saved, persisted -> buildDestPresets(drives, saved, persisted) },
            onChoose = { chooseDest(it) },
            onTapInternal = { chooseDest(Destinations.file(File(baseDir, Destinations.ORGANIZED_DIR).absolutePath, Destinations.PRESET_ORGANIZED, scanDrives())) },
            onTapExternal = { drive -> onExternalDriveTap(drive) },
            onPickFile = { pickDestFile() },
            onPickSaf = { drive -> launchSafPicker(drive) },
            emptyCurrentText = "아직 저장 위치를 고르지 않았어요. USB·외장하드를 고르세요.",
            customNameProvider = { customFolderName },
            onCustomNameChanged = { raw -> onCustomFolderNameChanged(raw) },
            previewProvider = { raw -> buildDestPreview(raw) }
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                StorageEvents.version.collect { storagePanel?.refresh() }
            }
        }

        jobBinder = JobPanelBinder(this, binding.root, setOf("selective")) { st ->
            val text = buildString {
                append(st.step).append(" — ").append(st.message)
                if (!st.error.isNullOrBlank()) {
                    if (isNotBlank()) append("\n")
                    append("⚠️ ").append(st.error)
                }
            }
            showSelResult(text)
            updateSummary()
        }
        jobBinder?.start()

        val pending = File(File(baseDir, "Movies"), Destinations.USB_PENDING_DIR)
        val startRoot = if (pending.isDirectory) pending else baseDir
        setFileRoot(startRoot)
        updateDestUi()
        storagePanel?.refresh()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        storagePanel = null
        _binding = null
    }

    // ------------------------------------------------------------------
    //  원본 루트
    // ------------------------------------------------------------------

    private fun setFileRoot(dir: File) {
        if (!dir.isDirectory) {
            Toast.makeText(requireContext(), "폴더를 찾을 수 없어요: ${dir.path}", Toast.LENGTH_SHORT).show()
            return
        }
        fileRoot = dir
        safRootTreeUri = null
        safRootLabel = null
        currentRelDir = ""
        safStack.clear()
        selection.clear()
        updateRootUi()
        updateDestUi()
        updateSummary()
        reloadListing()
    }

    private fun setSafRoot(uri: Uri) {
        val ctx = requireContext()
        val doc = try {
            DocumentFile.fromTreeUri(ctx, uri)
        } catch (_: Exception) {
            null
        }
        if (doc == null || !doc.isDirectory) {
            Toast.makeText(ctx, "선택한 폴더에 접근할 수 없어요.", Toast.LENGTH_SHORT).show()
            return
        }
        fileRoot = null
        safRootTreeUri = uri.toString()
        safRootLabel = SafOps.treeDisplayName(ctx, uri)
        safStack.clear()
        safStack.add(DocLevel(uri.toString(), ""))
        selection.clear()
        updateRootUi()
        updateDestUi()
        updateSummary()
        reloadListing()
    }

    private fun updateRootUi() {
        val b = _binding ?: return
        b.selRootPath.text = when {
            fileRoot != null -> "원본 위치: ${fileRoot?.absolutePath}"
            safRootTreeUri != null -> "원본 위치(SAF): ${safRootLabel ?: safRootTreeUri}"
            else -> "원본 위치: (고르지 않음)"
        }
    }

    private fun docFromUri(uriStr: String): DocumentFile? {
        val ctx = requireContext()
        val uri = Uri.parse(uriStr)
        return try {
            DocumentFile.fromTreeUri(ctx, uri) ?: DocumentFile.fromSingleUri(ctx, uri)
        } catch (_: Exception) {
            null
        }
    }

    private fun goUp() {
        if (safRootTreeUri != null) {
            if (safStack.size > 1) {
                safStack.removeAt(safStack.size - 1)
                reloadListing()
            }
            return
        }
        if (currentRelDir.isNotEmpty()) {
            currentRelDir = if (currentRelDir.contains('/')) currentRelDir.substringBeforeLast('/') else ""
            reloadListing()
        }
    }

    private fun openRow(row: SelectiveRow) {
        if (!row.isDir) return
        if (safRootTreeUri != null) {
            safStack.add(DocLevel(row.key, row.relPath))
        } else {
            currentRelDir = row.relPath
        }
        reloadListing()
    }

    // ------------------------------------------------------------------
    //  목록
    // ------------------------------------------------------------------

    private fun reloadListing() {
        val gen = ++listingGeneration
        val b = _binding ?: return
        b.selCurrentPath.text = "📂 불러오는 중…"
        viewLifecycleOwner.lifecycleScope.launch {
            val result: Pair<List<SelectiveRow>, String> = withContext(Dispatchers.IO) {
                if (safRootTreeUri != null) {
                    val level = safStack.lastOrNull() ?: return@withContext emptyList<SelectiveRow>() to ""
                    val doc = docFromUri(level.uri) ?: return@withContext emptyList<SelectiveRow>() to level.rel
                    listSafDir(doc, level.rel) to level.rel
                } else {
                    val root = fileRoot ?: return@withContext emptyList<SelectiveRow>() to ""
                    listFileDir(root, currentRelDir) to currentRelDir
                }
            }
            if (!isAdded || gen != listingGeneration) return@launch
            val bb = _binding ?: return@launch
            currentRows = result.first
            val rootLabel = if (safRootTreeUri != null) (safRootLabel ?: "SAF") else (fileRoot?.name ?: "")
            val rel = result.second
            bb.selCurrentPath.text = "📂 /$rootLabel" + (if (rel.isEmpty()) "" else "/$rel")
            bb.selListEmpty.visibility = if (currentRows.isEmpty()) View.VISIBLE else View.GONE
            adapter?.submit(currentRows, selection.keys)
            updateSummary()
        }
    }

    private fun listFileDir(root: File, relDir: String): List<SelectiveRow> {
        val dir = if (relDir.isEmpty()) root else File(root, relDir)
        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val deadline = System.currentTimeMillis() + 2500L
        val rows = ArrayList<SelectiveRow>()
        for (c in children.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))) {
            if (c.name.startsWith(".")) continue
            if (FileUtil.isSymlink(c)) continue
            val rel = if (relDir.isEmpty()) c.name else "$relDir/${c.name}"
            try {
                if (c.isDirectory) {
                    val stats = fileDirStats(c, deadline)
                    rows.add(
                        SelectiveRow(
                            key = rel, name = c.name, relPath = rel, isDir = true,
                            size = stats.first, count = stats.second, mtimeMs = c.lastModified(),
                            isVideo = false, isPhoto = false, isSaf = false, file = c, doc = null
                        )
                    )
                } else if (c.isFile) {
                    val kind = MediaTypes.mediaKind(c.name)
                    rows.add(
                        SelectiveRow(
                            key = rel, name = c.name, relPath = rel, isDir = false,
                            size = FileUtil.safeLength(c), count = 1, mtimeMs = c.lastModified(),
                            isVideo = kind == MediaTypes.VIDEO_KIND, isPhoto = kind == MediaTypes.PHOTO_KIND,
                            isSaf = false, file = c, doc = null
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
        return rows
    }

    private fun fileDirStats(dir: File, deadline: Long): Pair<Long, Int> {
        val key = dir.absolutePath
        statsCache[key]?.let { return it }
        var bytes = 0L
        var count = 0
        fun walk(d: File) {
            if (System.currentTimeMillis() > deadline) return
            val children = d.listFiles() ?: return
            for (c in children) {
                if (c.name.startsWith(".")) continue
                if (FileUtil.isSymlink(c)) continue
                if (c.isDirectory) {
                    walk(c)
                } else if (c.isFile) {
                    count++
                    bytes += FileUtil.safeLength(c)
                }
            }
        }
        walk(dir)
        return bytes to count
    }

    private fun listSafDir(doc: DocumentFile, relDir: String): List<SelectiveRow> {
        val children = SafOps.listChildrenSafe(doc)
            .sortedWith(compareBy<DocumentFile>({ !it.isDirectory }, { (it.name ?: "").lowercase() }))
        val rows = ArrayList<SelectiveRow>()
        for (c in children) {
            val name = c.name ?: continue
            if (name.startsWith(".")) continue
            val rel = if (relDir.isEmpty()) name else "$relDir/$name"
            try {
                if (c.isDirectory) {
                    val stats = SafOps.countTree(c, System.currentTimeMillis() + 2000L)
                    rows.add(
                        SelectiveRow(
                            key = c.uri.toString(), name = name, relPath = rel, isDir = true,
                            size = stats.first, count = stats.second, mtimeMs = c.lastModified(),
                            isVideo = false, isPhoto = false, isSaf = true, file = null, doc = c
                        )
                    )
                } else if (c.isFile) {
                    val kind = MediaTypes.mediaKind(name)
                    rows.add(
                        SelectiveRow(
                            key = c.uri.toString(), name = name, relPath = rel, isDir = false,
                            size = try { c.length() } catch (_: Exception) { 0L }, count = 1,
                            mtimeMs = try { c.lastModified() } catch (_: Exception) { 0L },
                            isVideo = kind == MediaTypes.VIDEO_KIND, isPhoto = kind == MediaTypes.PHOTO_KIND,
                            isSaf = true, file = null, doc = c
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
        return rows
    }

    // ------------------------------------------------------------------
    //  선택
    // ------------------------------------------------------------------

    private fun entryFor(row: SelectiveRow): SelItem {
        val entry = SelectedEntry(
            key = row.key,
            name = row.name,
            relPath = row.relPath,
            isDir = row.isDir,
            size = row.size,
            count = if (row.isDir) row.count else 1,
            isSaf = row.isSaf
        )
        return SelItem(entry, row.file, row.doc)
    }

    private fun onRowToggle(row: SelectiveRow, checked: Boolean) {
        if (checked) {
            selection[row.key] = entryFor(row)
        } else {
            selection.remove(row.key)
        }
        updateSummary()
    }

    private fun selectAllCurrent() {
        for (row in currentRows) {
            selection[row.key] = entryFor(row)
        }
        adapter?.submit(currentRows, selection.keys)
        updateSummary()
    }

    private fun clearSelection() {
        selection.clear()
        adapter?.submit(currentRows, selection.keys)
        updateSummary()
    }

    private fun updateSummary() {
        val b = _binding ?: return
        val items = selection.values.toList()
        val totalBytes = items.sumOf { it.entry.size }
        val totalFiles = items.sumOf { it.entry.count }
        b.selSummaryText.text = "선택됨: ${items.size}개 항목 (파일 ${totalFiles}개) · 총 ${Formatting.formatSize(totalBytes)}"
        val bigFiles = items.count { !it.entry.isDir && it.entry.size >= Fat32.WARN_BYTES }
        if (bigFiles > 0) {
            b.selFat32Banner.visibility = View.VISIBLE
            b.selFat32Banner.text = "⚠️ 4GB 이상 파일 ${bigFiles}개가 선택됐어요 — FAT32 USB에는 넣을 수 없어요. exFAT 포맷 USB를 쓰세요."
        } else {
            b.selFat32Banner.visibility = View.GONE
        }
        b.btnSelCopy.isEnabled = items.isNotEmpty() && !JobCenter.isRunning()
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
        selDest = choice
        updateDestUi()
    }

    private fun buildDestPreview(raw: String): String {
        val d = selDest ?: return "저장 위치 미리보기: 저장 위치를 먼저 골라 주세요"
        return destinationPreviewText(Destinations.previewBaseLabel(d), raw, PREVIEW_MODE_SELECTIVE)
    }

    private fun onCustomFolderNameChanged(raw: String) {
        customFolderName = raw
        context?.let { CustomNamePrefs.set(it, CustomNamePrefs.KEY_SELECTIVE, raw) }
    }

    private fun pickDestFile() {
        val start = selDest?.let { Destinations.filePathOf(it) } ?: baseDir
        FolderPicker.show(requireContext(), start, "저장 위치 선택") { dir ->
            chooseDest(Destinations.file(dir.absolutePath, Destinations.PRESET_CUSTOM, scanDrives()))
        }
    }

    private fun launchSafPicker(drive: StorageDrive?) {
        pendingSafDrive = drive
        try {
            safDestLauncher.launch(StorageVolumeHelper.openTreeIntent(requireContext(), drive))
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
        val pending = Destinations.file(
            File(File(baseDir, "Movies"), Destinations.USB_PENDING_DIR).absolutePath,
            Destinations.PRESET_USB_PENDING,
            drives
        )
        out.add(StoragePanel.QuickPreset("내장 · Movies/USB백업대기", Destinations.same(selDest, pending)) { chooseDest(pending) })
        val organized = Destinations.file(File(baseDir, Destinations.ORGANIZED_DIR).absolutePath, Destinations.PRESET_ORGANIZED, drives)
        out.add(StoragePanel.QuickPreset("내장 · 정리됨", Destinations.same(selDest, organized)) { chooseDest(organized) })
        StoragePanel.addExternalPresets(out, selDest, drives, saved, persisted) { chooseDest(it) }
        return out
    }

    private fun destInvalidReason(): String? {
        val d = selDest
        if (d == null) return "저장 위치를 골라 주세요."
        val dPath = if (d.kind == Destinations.KIND_FILE) d.path else null
        val dTree = if (d.kind == Destinations.KIND_SAF) d.treeUri else null
        if (d.kind == Destinations.KIND_INPLACE) return "이 탭에서는 저장 위치를 골라 주세요."
        val rootPath = fileRoot?.absolutePath
        if (rootPath != null && dPath != null) {
            if (Names.isWithin(dPath, rootPath)) {
                return "복사할 원본 폴더 안에는 저장할 수 없어요. 원본과 다른 폴더(USB 등)를 골라 주세요."
            }
        }
        if (safRootTreeUri != null && dTree != null) {
            return "SAF 원본에서 SAF 저장 위치로는 한 번에 복사할 수 없어요. 둘 중 하나는 일반 폴더로 골라 주세요."
        }
        if (dPath != null && (dPath == logDir.absolutePath || Names.isWithin(dPath, logDir.absolutePath))) {
            return "기록(로그) 폴더에는 저장할 수 없어요. 다른 폴더를 골라 주세요."
        }
        val effPath = Destinations.effectiveFilePath(d, customFolderName)?.absolutePath
        if (effPath != null && (effPath == logDir.absolutePath || Names.isWithin(effPath, logDir.absolutePath))) {
            return "기록(로그) 폴더에는 저장할 수 없어요. 다른 폴더를 골라 주세요."
        }
        return null
    }

    private fun updateDestUi() {
        storagePanel?.refresh()
    }

    // ------------------------------------------------------------------
    //  복사
    // ------------------------------------------------------------------

    private fun showSelResult(text: String) {
        val b = _binding ?: return
        b.selResultText.visibility = View.VISIBLE
        b.selResultText.text = text
    }

    private fun onCopyClick() {
        if (JobCenter.isRunning()) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요. 끝나거나 중단된 뒤에 다시 눌러 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        val reason = destInvalidReason()
        if (reason != null) {
            Toast.makeText(requireContext(), reason, Toast.LENGTH_LONG).show()
            showSelResult("⚠️ $reason")
            return
        }
        if (selection.isEmpty()) {
            Toast.makeText(requireContext(), "복사할 폴더나 파일을 하나 이상 선택해 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = requireContext()
        val d = selDest ?: return
        val needsPermission = safRootTreeUri == null || d.kind == Destinations.KIND_FILE
        if (needsPermission && !StorageUtil.hasAllFilesAccess(ctx)) {
            showSelResult("모든 파일 접근 권한이 필요해요.\n맨 위의 [모든 파일 접근 허용 설정 열기]를 눌러 허용해 주세요.")
            return
        }
        val deleteOriginal = binding.chkSelDeleteOriginal.isChecked
        val removeEmpty = binding.chkSelRemoveEmpty.isChecked && deleteOriginal
        val opts = SelectiveOptions(
            sourceRootPath = fileRoot?.absolutePath,
            sourceRootTreeUri = safRootTreeUri,
            destPath = if (d.kind == Destinations.KIND_FILE) Destinations.effectiveFilePath(d, customFolderName)?.absolutePath else null,
            destTreeUri = if (d.kind == Destinations.KIND_SAF) d.treeUri else null,
            destLabel = Destinations.effectiveLabel(d, customFolderName),
            deleteOriginal = deleteOriginal,
            removeEmptyDirs = removeEmpty,
            selections = selection.values.map { item ->
                val e = item.entry
                SelectiveSelection(
                    key = e.key,
                    name = e.name,
                    relPath = e.relPath,
                    isDir = e.isDir,
                    isSaf = e.isSaf,
                    filePath = item.file?.absolutePath,
                    docUri = item.doc?.uri?.toString()
                )
            },
            destSubDir = if (d.kind == Destinations.KIND_SAF) Destinations.effectiveSafSubDir(d, customFolderName) else null
        )
        val b = _binding ?: return
        b.btnSelCopy.isEnabled = false
        showSelResult("선택한 항목을 확인하는 중…")
        viewLifecycleOwner.lifecycleScope.launch {
            val scan: SelectionScan = withContext(Dispatchers.IO) {
                SelectiveCopier.scan(requireContext().applicationContext, opts, logDir)
            }
            if (!isAdded) return@launch
            _binding?.let { it.btnSelCopy.isEnabled = true }
            if (scan.files.isEmpty()) {
                val msg = scan.warnings.firstOrNull() ?: "선택한 항목에서 복사할 파일을 찾지 못했어요."
                showSelResult("❌ $msg")
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (opts.destPath != null) {
                val free = StorageMath.freeBytes(File(opts.destPath))
                if (free != null && free < scan.totalBytes + Fat32.SPACE_SAFETY_MARGIN_BYTES) {
                    val msg = "저장 공간이 부족해 시작할 수 없어요. 약 ${Formatting.formatSize(scan.totalBytes)}를 복사하려면 공간이 더 필요한데, 남은 공간은 ${Formatting.formatSize(free)} 뿐이에요. 다른 저장 위치를 골라 주세요."
                    showSelResult("⚠️ $msg")
                    Toast.makeText(requireContext(), "저장 공간이 부족해요.", Toast.LENGTH_LONG).show()
                    return@launch
                }
            }
            if (scan.fat32Files.isNotEmpty()) {
                val bb = _binding
                if (bb != null) {
                    bb.selFat32Banner.visibility = View.VISIBLE
                    bb.selFat32Banner.text =
                        "⚠️ 선택한 항목에 4GB 이상 파일 ${scan.fat32Files.size}개가 있어요 — FAT32 USB에는 넣을 수 없어요. exFAT 포맷 USB를 쓰세요."
                }
            }
            val msg = StringBuilder()
            msg.append("선택한 항목에서 파일 ${scan.files.size}개 (${Formatting.formatSize(scan.totalBytes)})를\n")
                .append(opts.destLabel).append(" 로 복사+검증 할까요?\n")
            msg.append("영상 ${scan.videoCount}개 · 사진 ${scan.photoCount}개 · 기타 ${scan.files.size - scan.videoCount - scan.photoCount}개\n")
            if (scan.fat32Files.isNotEmpty()) {
                msg.append("\n⚠️ 4GB 이상 파일 ${scan.fat32Files.size}개 — FAT32 USB에는 넣을 수 없어요. exFAT USB를 쓰세요.\n")
                scan.fat32Files.take(8).forEach { f ->
                    msg.append("· ").append(f.name).append(" (").append(Formatting.formatSize(f.size)).append(") — ").append(f.displayPath).append("\n")
                }
                if (scan.fat32Files.size > 8) msg.append("· … 외 ").append(scan.fat32Files.size - 8).append("개\n")
            }
            if (opts.deleteOriginal) {
                msg.append("\n⚠️ 복사+검증을 통과한 원본 파일은 삭제돼요 (되돌릴 수 없음).\n")
            }
            if (scan.warnings.isNotEmpty()) {
                msg.append("\n주의: ").append(scan.warnings.first()).append("\n")
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("선택 복사 시작")
                .setMessage(msg.toString().trimEnd())
                .setNegativeButton("취소", null)
                .setPositiveButton("복사") { _, _ -> startCopy(opts, scan) }
                .show()
        }
    }

    private fun startCopy(opts: SelectiveOptions, scan: SelectionScan) {
        val ctx = requireContext().applicationContext
        val started = JobCenter.start(requireContext(), "selective", scan.files.size, scan.totalBytes) { reporter ->
            SelectiveCopier.run(ctx, opts, scan, baseDir, logDir, reporter)
        }
        if (!started) {
            Toast.makeText(requireContext(), "이미 작업이 진행 중이에요.", Toast.LENGTH_SHORT).show()
            return
        }
        showSelResult("선택 복사를 시작했어요. 아래 진행 상황을 확인해 주세요.")
        updateSummary()
    }
}
