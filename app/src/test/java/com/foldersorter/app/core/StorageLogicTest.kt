package com.foldersorter.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** v1.1.0 저장 위치 선택 · 외장하드 인식 로직 테스트 (순수 Kotlin, 안드로이드 기기 없이 실행) */
class StorageLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val gib = 1024L * 1024L * 1024L
    private val tib = 1024L * gib

    private fun internalDrive(free: Long = 12L * gib, total: Long = 256L * gib) = StorageDrive(
        id = "primary", volumeId = "primary", name = StorageLabels.INTERNAL_NAME,
        rootPath = "/storage/emulated/0", removable = false, isPrimary = true,
        mounted = true, totalBytes = total, freeBytes = free
    )

    private fun usbDrive(
        volumeId: String = "1A2B-3C4D",
        name: String = "USB 드라이브",
        mounted: Boolean = true,
        free: Long? = (34L * tib) / 10,   // 3.40 TB
        total: Long? = (49L * tib) / 10   // 4.90 TB
    ) = StorageDrive(
        id = "vol:$volumeId", volumeId = volumeId, name = name,
        rootPath = "/storage/$volumeId", removable = true, isPrimary = false,
        mounted = mounted, totalBytes = total, freeBytes = free
    )

    private fun massStorageUsb() = UsbDeviceSummary(
        deviceName = "/dev/bus/usb/001/002", vendorId = 0x0480, productId = 0x2000,
        deviceClass = 0, interfaceClasses = listOf(8, 6)
    )

    private fun hidStick() = UsbDeviceSummary(
        deviceName = "/dev/bus/usb/001/003", vendorId = 0x1234, productId = 0x5678,
        deviceClass = 0, interfaceClasses = listOf(3)
    )

    // -------------------- Formatting (TB) --------------------

    @Test
    fun formatSize_supportsTerabytes() {
        assertEquals("4.00 GB", Formatting.formatSize(4L * gib))
        assertEquals("3.40 TB", Formatting.formatSize((34L * tib) / 10))
        assertEquals("4.90 TB", Formatting.formatSize((49L * tib) / 10))
        assertEquals("1.00 TB", Formatting.formatSize(tib))
    }

    // -------------------- StorageLabels --------------------

    @Test
    fun capacityText_variants() {
        assertEquals(
            "남은 공간 3.40 TB / 4.90 TB",
            StorageLabels.capacityText((34L * tib) / 10, (49L * tib) / 10)
        )
        assertEquals("남은 공간 1.00 GB", StorageLabels.capacityText(gib, null))
        assertEquals("전체 2.00 GB · 남은 공간 확인 불가", StorageLabels.capacityText(null, 2L * gib))
        assertEquals("남은 공간 확인 불가", StorageLabels.capacityText(null, null))
    }

    @Test
    fun statusBadge_mountedPermissionStates() {
        assertEquals("바로 사용 가능", StorageLabels.statusBadge(mounted = true, hasPermission = true))
        assertEquals("터치해 권한 연결", StorageLabels.statusBadge(mounted = true, hasPermission = false))
        assertEquals("연결 안 됨", StorageLabels.statusBadge(mounted = false, hasPermission = false))
        assertEquals("연결 안 됨", StorageLabels.statusBadge(mounted = false, hasPermission = true))
    }

    @Test
    fun driveTitleAndSubLine_areFriendlyKorean() {
        val usb = usbDrive()
        assertEquals("🔌 USB 드라이브", StorageLabels.driveTitle(usb))
        assertEquals("📱 내장 저장공간", StorageLabels.driveTitle(internalDrive()))
        assertEquals(
            "남은 공간 3.40 TB / 4.90 TB · 터치해 권한 연결",
            StorageLabels.driveSubLine(usb, hasSafPermission = false)
        )
        assertEquals(
            "남은 공간 3.40 TB / 4.90 TB · 바로 사용 가능",
            StorageLabels.driveSubLine(usb, hasSafPermission = true)
        )
        // 내장은 권한 연결 없이도 바로 사용 가능
        assertTrue(StorageLabels.driveSubLine(internalDrive(), hasSafPermission = false).endsWith("바로 사용 가능"))
        // 연결 안 된 외장하드
        assertTrue(StorageLabels.driveSubLine(usbDrive(mounted = false, free = null, total = null), false).endsWith("연결 안 됨"))
    }

    @Test
    fun filePathLabel_hidesRawPaths() {
        val drives = listOf(internalDrive(), usbDrive())
        assertEquals("내장 저장공간", StorageLabels.filePathLabel("/storage/emulated/0/", drives))
        assertEquals(
            "내장 저장공간 › Movies/USB백업대기",
            StorageLabels.filePathLabel("/storage/emulated/0/Movies/USB백업대기", drives)
        )
        assertEquals("USB 드라이브 › 정리됨", StorageLabels.filePathLabel("/storage/1A2B-3C4D/정리됨", drives))
        assertEquals("USB 드라이브", StorageLabels.filePathLabel("/storage/1A2B-3C4D/", drives))
        // 드라이브 목록이 없어도 UUID 를 예쁘게
        assertEquals("외장하드 (ABCD-1234) › 영상", StorageLabels.filePathLabel("/storage/ABCD-1234/영상", emptyList()))
        assertEquals("폴더 › 내폴더", StorageLabels.filePathLabel("/data/local/tmp/내폴더", emptyList()))
    }

    // -------------------- TreeUriInfo / SAF label --------------------

    @Test
    fun treeUri_parsesExternalStorageTree() {
        val primary = "content://com.android.externalstorage.documents/tree/primary%3AMovies%2FUSB%EB%B0%B1%EC%97%85%EB%8C%80%EA%B8%B0"
        val p = TreeUriInfo.parse(primary)
        assertNotNull(p)
        assertEquals("primary", p!!.volumeId)
        assertEquals("Movies/USB백업대기", p.relPath)
        assertEquals("내장 저장공간 › Movies/USB백업대기", TreeUriInfo.friendlyLabel(primary))
        assertFalse(TreeUriInfo.isExternalTree(primary))

        val usb = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        val u = TreeUriInfo.parse(usb)
        assertEquals("1A2B-3C4D", u!!.volumeId)
        assertEquals("", u.relPath)
        assertTrue(TreeUriInfo.isExternalTree(usb))
        assertEquals("외장하드 (1A2B-3C4D)", TreeUriInfo.friendlyLabel(usb))
        // 실제 외장하드 이름이 있으면 그 이름으로
        assertEquals("USB 드라이브", TreeUriInfo.friendlyLabel(usb, listOf(internalDrive(), usbDrive())))

        val usbSub = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A%EC%A0%95%EB%A6%AC%EB%90%A8"
        assertEquals("USB 드라이브 › 정리됨", TreeUriInfo.friendlyLabel(usbSub, listOf(usbDrive())))
        assertEquals("1A2B-3C4D", TreeUriInfo.volumeIdOf(usbSub))
        assertFalse(TreeUriInfo.friendlyLabel(usbSub, listOf(usbDrive())).contains("content://"))
    }

    @Test
    fun treeUri_nonExternalProviderAndInvalidInputs() {
        assertEquals("다운로드 폴더", TreeUriInfo.friendlyLabel("content://com.android.providers.downloads.documents/tree/downloads"))
        assertEquals("저장 위치", TreeUriInfo.friendlyLabel(""))
        assertEquals("저장 위치", TreeUriInfo.friendlyLabel("not a uri"))
        assertNull(TreeUriInfo.parse(null))
        assertFalse(TreeUriInfo.isTreeUri("https://example.com"))
        assertTrue(TreeUriInfo.isTreeUri("content://x/tree/y"))
        assertFalse(TreeUriInfo.isExternalTree("content://com.android.providers.downloads.documents/tree/downloads"))
        assertEquals("primary", TreeUriInfo.normalizedVolumeId("content://com.android.externalstorage.documents/tree/home%3ADocuments"))
    }

    @Test
    fun safLabel_appendsSubFolder() {
        val usb = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        val drives = listOf(usbDrive())
        assertEquals("USB 드라이브", StorageLabels.safLabel(usb, null, drives))
        assertEquals("USB 드라이브 › 정리됨", StorageLabels.safLabel(usb, "정리됨", drives))
        assertEquals("USB 드라이브 › 정리됨", StorageLabels.safLabel(usb, "/정리됨/", drives))
        // 하위 경로가 있는 트리
        val sub = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A%EB%B0%B1%EC%97%85"
        assertEquals("USB 드라이브 › 백업 › 정리됨", StorageLabels.safLabel(sub, "정리됨", drives))
    }

    @Test
    fun joinRelDir_combinesSubFolderSafely() {
        assertEquals("정리됨/영상/2026-07", StorageLabels.joinRelDir("정리됨", "영상/2026-07"))
        assertEquals("영상/2026-07", StorageLabels.joinRelDir(null, "영상/2026-07"))
        assertEquals("영상/2026-07", StorageLabels.joinRelDir("", "영상/2026-07"))
        assertEquals("정리됨", StorageLabels.joinRelDir("정리됨", ""))
        assertEquals("", StorageLabels.joinRelDir(null, null))
        assertEquals("a/b", StorageLabels.joinRelDir("/a/", "/b/"))
    }

    // -------------------- Destinations --------------------

    @Test
    fun destinations_buildFriendlyChoicesAndCompare() {
        val drives = listOf(internalDrive(), usbDrive())
        val usbTree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"

        val inPlace = Destinations.inPlace()
        assertEquals(Destinations.KIND_INPLACE, inPlace.kind)
        assertTrue(inPlace.label.contains("원래 폴더별"))

        val pending = Destinations.file("/storage/emulated/0/Movies/USB백업대기", Destinations.PRESET_USB_PENDING, drives)
        assertEquals(Destinations.KIND_FILE, pending.kind)
        assertEquals("내장 저장공간 › Movies/USB백업대기", pending.label)
        assertNull(pending.treeUri)

        val extRoot = Destinations.saf(usbTree, null, Destinations.PRESET_EXT_ROOT, drives)
        val extOrg = Destinations.saf(usbTree, "정리됨", Destinations.PRESET_EXT_ORGANIZED, drives)
        assertEquals("USB 드라이브", extRoot.label)
        assertEquals("USB 드라이브 › 정리됨", extOrg.label)
        assertEquals("정리됨", extOrg.subDir)
        assertEquals(Destinations.KIND_SAF, extOrg.kind)

        assertTrue(Destinations.same(extRoot, Destinations.saf(usbTree, null, null, drives)))
        assertFalse(Destinations.same(extRoot, extOrg))
        assertFalse(Destinations.same(pending, extRoot))
        assertFalse(Destinations.same(null, pending))

        assertEquals(File("/storage/emulated/0/Movies/USB백업대기"), Destinations.filePathOf(pending))
        assertNull(Destinations.filePathOf(extOrg))
        assertNull(Destinations.filePathOf(inPlace))
    }

    @Test
    fun externalPresets_onlyForGrantedExternalVolumes() {
        val drives = listOf(internalDrive(), usbDrive())
        val usbTree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        val internalTree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"
        val saved = listOf(
            SavedTreeRef(usbTree, "1A2B-3C4D"),
            SavedTreeRef(internalTree, "primary")
        )
        // 외장하드 권한이 살아 있으면 루트 · 정리됨 두 가지
        val withPerm = Destinations.externalPresets(drives, saved, setOf(usbTree, internalTree))
        assertEquals(2, withPerm.size)
        assertEquals("USB 드라이브 루트", withPerm[0].first)
        assertEquals(Destinations.PRESET_EXT_ROOT, withPerm[0].second.preset)
        assertEquals("USB 드라이브 › 정리됨", withPerm[1].first)
        assertEquals("정리됨", withPerm[1].second.subDir)
        assertEquals("USB 드라이브 › 정리됨", withPerm[1].second.label)

        // 권한이 끊긴 트리는 빠른 선택에서 빠짐
        val revoked = Destinations.externalPresets(drives, saved, emptySet())
        assertTrue(revoked.isEmpty())

        // 드라이브 목록에 없어도 UUID 이름으로 보여 줌
        val noDrives = Destinations.externalPresets(emptyList(), listOf(SavedTreeRef(usbTree, "1A2B-3C4D")), setOf(usbTree))
        assertEquals("외장하드 (1A2B-3C4D) 루트", noDrives[0].first)
    }

    // -------------------- UsbDiagnostics --------------------

    @Test
    fun usbMassStorageDetection() {
        assertTrue(UsbDiagnostics.isMassStorage(listOf(8)))
        assertTrue(UsbDiagnostics.isMassStorage(listOf(3, 8, 6)))
        assertTrue(UsbDiagnostics.isMassStorage(emptyList(), deviceClass = 8))
        assertFalse(UsbDiagnostics.isMassStorage(listOf(3)))
        assertFalse(UsbDiagnostics.isMassStorage(emptyList(), deviceClass = 0))
        assertTrue(massStorageUsb().isMassStorage)
        assertFalse(hidStick().isMassStorage)

        assertEquals("USB 장치 없음", UsbDiagnostics.usbSummaryLine(emptyList()))
        assertEquals("USB 장치 1개 감지 · 저장장치(외장하드) 1개", UsbDiagnostics.usbSummaryLine(listOf(massStorageUsb())))
        assertEquals("USB 장치 2개 감지 · 그중 저장장치(외장하드) 1개", UsbDiagnostics.usbSummaryLine(listOf(massStorageUsb(), hidStick())))
        assertEquals("USB 장치 1개 감지 · 저장장치(외장하드) 없음", UsbDiagnostics.usbSummaryLine(listOf(hidStick())))
    }

    @Test
    fun diagnose_okWhenRemovableVolumeMounted() {
        val diag = UsbDiagnostics.diagnose(listOf(internalDrive(), usbDrive()), listOf(massStorageUsb()))
        assertEquals(UsbDiagnostics.LEVEL_OK, diag.level)
        assertTrue(diag.title.contains("1개"))
        assertTrue(diag.checks.isEmpty())
        assertEquals("USB 장치 1개 감지 · 저장장치(외장하드) 1개", diag.usbSummary)
        assertEquals(1, diag.mountedExternalCount)
        assertEquals(1, diag.massStorageCount)
    }

    @Test
    fun diagnose_usbPluggedButNotMounted() {
        // 내장만 있고, USB 저장장치는 꽂혔는데 볼륨이 마운트되지 않음
        val diag = UsbDiagnostics.diagnose(listOf(internalDrive()), listOf(massStorageUsb()))
        assertEquals(UsbDiagnostics.LEVEL_USB_NOT_MOUNTED, diag.level)
        assertTrue(diag.title.contains("USB"))
        assertEquals(3, diag.checks.size)
        assertTrue(diag.checks[0].contains("exFAT"))
        assertTrue(diag.checks[0].contains("NTFS"))
        assertTrue(diag.checks[1].contains("전원"))
        assertTrue(diag.checks[2].contains("OTG"))
        assertEquals(1, diag.massStorageCount)
        assertEquals(0, diag.mountedExternalCount)
    }

    @Test
    fun diagnose_unmountedRemovableVolumeAlsoWarns() {
        val diag = UsbDiagnostics.diagnose(listOf(internalDrive(), usbDrive(mounted = false, free = null, total = null)), emptyList())
        assertEquals(UsbDiagnostics.LEVEL_USB_NOT_MOUNTED, diag.level)
        assertEquals(3, diag.checks.size)
    }

    @Test
    fun diagnose_notFoundWhenNothingPlugged() {
        val diag = UsbDiagnostics.diagnose(listOf(internalDrive()), emptyList())
        assertEquals(UsbDiagnostics.LEVEL_NOT_FOUND, diag.level)
        assertTrue(diag.title.contains("외장하드"))
        assertEquals(3, diag.checks.size)
        assertTrue(diag.usbSummary.contains("없음"))
        // 저장장치가 아닌 USB(마우스·키보드 등)만 있어도 외장하드 못 찾음으로 안내
        val diagHid = UsbDiagnostics.diagnose(listOf(internalDrive()), listOf(hidStick()))
        assertEquals(UsbDiagnostics.LEVEL_NOT_FOUND, diagHid.level)
        assertEquals("USB 장치 1개 감지 · 저장장치(외장하드) 없음", diagHid.usbSummary)
    }

    // -------------------- FolderSortEngine: 저장 위치 (폴더) --------------------

    @Test
    fun folderSort_destinationRoot_movesIntoChosenFolderAndUndo() {
        val base = tmp.newFolder("base_dest")
        val log = tmp.newFolder("logs_dest")
        val destRoot = tmp.newFolder("my_dest")
        val download = File(base, "Download").apply { mkdirs() }
        File(download, "a.pdf").writeText("pdf")
        File(download, "b.jpg").writeText("jpg")
        val shots = File(base, "Pictures/Screenshots").apply { mkdirs() }
        val oldShot = File(shots, "old.png").apply { writeText("old") }
        oldShot.setLastModified(System.currentTimeMillis() - 40L * 24L * 3600L * 1000L)

        val preview = FolderSortEngine.preview(
            base, log, download = true, kakao = false, screenshots = true, days = 30,
            destRoot = destRoot, destLabel = "내장 저장공간 › 내보내기"
        )
        assertTrue(preview.ok)
        assertFalse(preview.isInPlace)
        assertFalse(preview.isSafDest)
        assertEquals(destRoot.absolutePath, preview.destRootPath)
        assertEquals("내장 저장공간 › 내보내기", preview.destLabel)
        assertEquals(3, preview.totalMoves)
        assertTrue(FolderSortEngine.summaryText(preview).contains("저장 위치: 내장 저장공간 › 내보내기"))

        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertEquals(3, run.moved)
        assertTrue(File(destRoot, "문서/a.pdf").exists())
        assertTrue(File(destRoot, "사진/b.jpg").exists())
        assertTrue(File(destRoot, "오래된캡처/old.png").exists())
        assertFalse(File(download, "a.pdf").exists())
        assertNotNull(run.undoLogName)

        // 되돌리기 가능
        val undo = UndoEngine.undo(log, null)
        assertTrue(undo.ok)
        assertEquals(3, undo.restored)
        assertTrue(File(download, "a.pdf").exists())
    }

    @Test
    fun folderSort_destinationRoot_dedupesAcrossTargets() {
        val base = tmp.newFolder("base_dest2")
        val log = tmp.newFolder("logs_dest2")
        val destRoot = tmp.newFolder("my_dest2")
        File(base, "Download").apply { mkdirs() }
        File(base, "Download/KakaoTalk").apply { mkdirs() }
        File(base, "Download/a.pdf").writeText("1")
        File(base, "Download/KakaoTalk/a.pdf").writeText("2")

        val preview = FolderSortEngine.preview(
            base, log, download = true, kakao = true, screenshots = false, days = 30,
            destRoot = destRoot, destLabel = "내보내기"
        )
        assertEquals(2, preview.totalMoves)
        val dests = preview.results.flatMap { it.moves }.map { File(it.dst).name }.sorted()
        assertEquals(listOf("a.pdf", "a_1.pdf"), dests)

        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertEquals(2, run.moved)
        assertTrue(File(destRoot, "문서/a.pdf").exists())
        assertTrue(File(destRoot, "문서/a_1.pdf").exists())
    }

    // -------------------- FolderSortEngine: 저장 위치 (SAF 외장하드) --------------------

    @Test
    fun folderSort_safDestination_previewsVirtualPathsAndNeedsAppContext() {
        val base = tmp.newFolder("base_saf")
        val log = tmp.newFolder("logs_saf")
        val download = File(base, "Download").apply { mkdirs() }
        File(download, "a.pdf").writeText("pdf")
        File(download, "c.mp4").writeText("mp4")
        // 같은 이름이 이미 내장 Download/문서 에 있어도 SAF 미리보기는 원래 이름 그대로여야 함
        File(download, "문서").mkdirs()
        File(download, "문서/a.pdf").writeText("old")

        val tree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        val preview = FolderSortEngine.preview(
            base, log, download = true, kakao = false, screenshots = false, days = 30,
            destTreeUri = tree, destLabel = "USB 드라이브"
        )
        assertTrue(preview.ok)
        assertTrue(preview.isSafDest)
        assertEquals(tree, preview.destTreeUri)
        assertNull(preview.destRootPath)
        assertEquals(2, preview.totalMoves)
        val moves = preview.results.flatMap { it.moves }
        val pdf = moves.first { it.src.endsWith("a.pdf") }
        assertEquals("문서", pdf.category)
        assertEquals("a.pdf", File(pdf.dst).name)
        assertTrue(pdf.dst.startsWith(FolderSortEngine.SAF_VIRTUAL_ROOT))
        val mp4 = moves.first { it.src.endsWith("c.mp4") }
        assertEquals("영상", mp4.category)
        assertTrue(FolderSortEngine.summaryText(preview).contains("복사+검증"))

        // 안드로이드 Context 없이(단위 테스트) 실행하면 안전하게 실패 안내
        val run = FolderSortEngine.execute(preview, base, log)
        assertFalse(run.ok)
        assertTrue(run.error!!.contains("앱 화면"))
        assertTrue(File(download, "a.pdf").exists())
        assertTrue(File(download, "c.mp4").exists())
    }

    @Test
    fun folderSort_inPlaceDefaultHasNoDestinationFields() {
        val base = tmp.newFolder("base_inplace")
        val log = tmp.newFolder("logs_inplace")
        File(base, "Download").apply { mkdirs() }
        File(base, "Download/a.pdf").writeText("pdf")
        val preview = FolderSortEngine.preview(base, log, download = true, kakao = false, screenshots = false, days = 30)
        assertTrue(preview.isInPlace)
        assertFalse(preview.isSafDest)
        assertNull(preview.destTreeUri)
        assertNull(preview.destRootPath)
        assertNull(preview.destLabel)
        assertEquals(File(base, "Download/문서/a.pdf").path, preview.results[0].moves[0].dst)
        assertFalse(FolderSortEngine.summaryText(preview).contains("저장 위치:"))
    }

    @Test
    fun videoOptionsAndSelectiveOptions_haveSubDirDefaults() {
        val opts = VideoOptions(
            sourceMode = "phone", sourceRoot = null, sourceRootName = "휴대폰",
            destPath = null, destTreeUri = null, destLabel = "",
            groupBy = Grouping.GROUP_MONTH, minMb = 0,
            includeVideos = true, includePhotos = true,
            prefixLocation = false, removeEmptyDirs = true,
            transferMode = "copy", deleteOriginal = false
        )
        assertNull(opts.destSubDir)
        assertEquals("정리됨", opts.copy(destSubDir = "정리됨").destSubDir)

        val sel = SelectiveOptions(
            sourceRootPath = "/a", sourceRootTreeUri = null, destPath = null,
            destTreeUri = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A",
            destLabel = "USB 드라이브", deleteOriginal = false, removeEmptyDirs = false,
            selections = emptyList()
        )
        assertNull(sel.destSubDir)
        assertEquals("정리됨", sel.copy(destSubDir = "정리됨").destSubDir)
    }
}
