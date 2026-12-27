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

/** v1.2.0 대상 폴더 직접 지정 · 만들 폴더 이름 · 저장 위치 미리보기 테스트 (순수 Kotlin) */
class V120CustomTargetTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val gib = 1024L * 1024L * 1024L

    private fun internalDrive() = StorageDrive(
        id = "primary", volumeId = "primary", name = StorageLabels.INTERNAL_NAME,
        rootPath = "/storage/emulated/0", removable = false, isPrimary = true,
        mounted = true, totalBytes = 256L * gib, freeBytes = 12L * gib
    )

    private fun usbDrive() = StorageDrive(
        id = "vol:1A2B-3C4D", volumeId = "1A2B-3C4D", name = "USB 드라이브",
        rootPath = "/storage/1A2B-3C4D", removable = true, isPrimary = false,
        mounted = true, totalBytes = 490L * gib / 100, freeBytes = 340L * gib / 100
    )

    private fun customFileSource(dir: File): CustomSourceFolder =
        CustomSources.fileSource(dir, listOf(internalDrive(), usbDrive()))

    // -------------------- sanitizeFolderName --------------------

    @Test
    fun sanitizeFolderName_blankAndWhitespaceOnlyBecomesEmpty() {
        assertEquals("", sanitizeFolderName(null))
        assertEquals("", sanitizeFolderName(""))
        assertEquals("", sanitizeFolderName("   "))
        assertEquals("", sanitizeFolderName("\t\n "))
        assertEquals("", sanitizeFolderName(" / "))
        assertEquals("", sanitizeFolderName("."))
        assertEquals("", sanitizeFolderName(".."))
        assertEquals("", sanitizeFolderName("..."))
    }

    @Test
    fun sanitizeFolderName_trimsAndCollapsesSpaces() {
        assertEquals("내 폴더", sanitizeFolderName("  내   폴더  "))
        assertEquals("여름 휴가 사진", sanitizeFolderName("여름 휴가 사진"))
        assertEquals("a b", sanitizeFolderName("a\t\tb"))
    }

    @Test
    fun sanitizeFolderName_replacesIllegalCharacters() {
        assertEquals("a_b_c_d_e_f_g_h_i_j", sanitizeFolderName("a/b\\c:d*e?f\"g<h>i|j"))
        assertEquals("2026_백업", sanitizeFolderName("2026:백업"))
        assertEquals("a_b", sanitizeFolderName("a//b"))
        assertEquals("정리됨", sanitizeFolderName("/정리됨/"))
        assertEquals("x_y", sanitizeFolderName("x\u0001y"))
    }

    @Test
    fun sanitizeFolderName_handlesDotRunsAndEdges() {
        assertEquals("", sanitizeFolderName(".."))
        assertEquals("a.b", sanitizeFolderName("a..b"))
        assertEquals("a.b", sanitizeFolderName("a....b"))
        assertEquals("정리.끝", sanitizeFolderName("  정리...끝. "))
        assertEquals("정리", sanitizeFolderName("._정리_."))
    }

    @Test
    fun sanitizeFolderName_keepsKoreanNamesAndLimitsLength() {
        assertEquals("2026_정리", sanitizeFolderName("2026_정리"))
        assertEquals("정리됨", sanitizeFolderName("정리됨"))
        assertEquals("가나다라마바사", sanitizeFolderName("가나다라마바사"))
        val long = "가".repeat(90)
        val out = sanitizeFolderName(long)
        assertEquals(FOLDER_NAME_MAX_LEN, out.length)
    }

    @Test
    fun shortenLabel_keepsTailFolderName() {
        assertEquals("내장 저장공간 › DCIM/Camera", shortenLabel("내장 저장공간 › DCIM/Camera", 40))
        val long = "내장 저장공간 › " + "아주긴폴더이름".repeat(6) + "/Camera"
        val short = shortenLabel(long, 20)
        assertEquals(20, short.length)
        assertTrue(short.startsWith("…"))
        assertTrue(short.endsWith("Camera"))
    }

    // -------------------- destinationPreviewText --------------------

    @Test
    fun destinationPreview_sortTab_withAndWithoutCustomName() {
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 2026_정리 › 문서 · 사진 · 영상",
            destinationPreviewText("USB 드라이브", "2026_정리", PREVIEW_MODE_SORT)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 문서 · 사진 · 영상",
            destinationPreviewText("USB 드라이브", "", PREVIEW_MODE_SORT)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 문서 · 사진 · 영상",
            destinationPreviewText("USB 드라이브", "   ", PREVIEW_MODE_SORT)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 문서 · 사진 · 영상",
            destinationPreviewText("USB 드라이브", null, PREVIEW_MODE_SORT)
        )
    }

    @Test
    fun destinationPreview_mediaTab_withAndWithoutCustomName() {
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 2026_정리 › 영상 / 2026-12",
            destinationPreviewText("USB 드라이브", "2026_정리", PREVIEW_MODE_MEDIA)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 영상 / 2026-12",
            destinationPreviewText("USB 드라이브", "", PREVIEW_MODE_MEDIA)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 2026_정리 › 영상 / 2026",
            destinationPreviewText("USB 드라이브", "2026_정리", PREVIEW_MODE_MEDIA, mediaExample = "영상 / 2026")
        )
    }

    @Test
    fun destinationPreview_selectiveTab_withAndWithoutCustomName() {
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 2026_정리",
            destinationPreviewText("USB 드라이브", "2026_정리", PREVIEW_MODE_SELECTIVE)
        )
        assertEquals(
            "저장 위치 미리보기: USB 드라이브",
            destinationPreviewText("USB 드라이브", "", PREVIEW_MODE_SELECTIVE)
        )
    }

    @Test
    fun destinationPreview_sanitizesIllegalCharsAndHandlesBlankBase() {
        assertEquals(
            "저장 위치 미리보기: USB 드라이브 › 2026_정리 › 문서 · 사진 · 영상",
            destinationPreviewText("USB 드라이브", "2026/정리", PREVIEW_MODE_SORT)
        )
        assertEquals(
            "저장 위치 미리보기: 저장 위치 › 정리됨",
            destinationPreviewText("  ", "정리됨", PREVIEW_MODE_SELECTIVE)
        )
    }

    @Test
    fun mediaGroupExample_matchesGroupingModes() {
        assertEquals("영상 / 2026-12", mediaGroupExample(Grouping.GROUP_MONTH))
        assertEquals("영상 / 2026-12_위치", mediaGroupExample(Grouping.GROUP_MONTH_LOCATION))
        assertEquals("영상 / 위치", mediaGroupExample(Grouping.GROUP_LOCATION))
        assertEquals("영상 / 2026", mediaGroupExample(Grouping.GROUP_YEAR))
        assertEquals("영상 / DCIM", mediaGroupExample(Grouping.GROUP_SOURCE))
    }

    // -------------------- Destinations helpers --------------------

    @Test
    fun destinations_effectivePathLabelAndSafSubDir() {
        val drives = listOf(internalDrive(), usbDrive())
        val fileChoice = Destinations.file("/storage/emulated/0/Movies/USB백업대기", Destinations.PRESET_USB_PENDING, drives)
        assertEquals(File("/storage/emulated/0/Movies/USB백업대기/2026_정리"), Destinations.effectiveFilePath(fileChoice, "2026_정리"))
        assertEquals(File("/storage/emulated/0/Movies/USB백업대기"), Destinations.effectiveFilePath(fileChoice, "  "))
        assertEquals("내장 저장공간 › Movies/USB백업대기 › 2026_정리", Destinations.effectiveLabel(fileChoice, "2026_정리"))
        assertEquals("내장 저장공간 › Movies/USB백업대기", Destinations.effectiveLabel(fileChoice, ""))
        assertEquals(File("/storage/emulated/0/Movies/USB백업대기/2026_정리"), Destinations.effectiveFilePath(fileChoice, "2026/정리"))

        val usbTree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        val safChoice = Destinations.saf(usbTree, "정리됨", Destinations.PRESET_EXT_ORGANIZED, drives)
        assertEquals("정리됨/2026_정리", Destinations.effectiveSafSubDir(safChoice, "2026_정리"))
        assertEquals("정리됨", Destinations.effectiveSafSubDir(safChoice, ""))
        assertEquals("USB 드라이브 › 정리됨 › 2026_정리", Destinations.effectiveLabel(safChoice, "2026_정리"))
        assertNull(Destinations.effectiveSafSubDir(fileChoice, "2026_정리"))
        assertNull(Destinations.effectiveFilePath(safChoice, "2026_정리"))

        val iri = Destinations.inPlace()
        assertEquals("원래 폴더 안", Destinations.previewBaseLabel(iri))
        assertEquals("원래 폴더 안 › 2026_정리", Destinations.effectiveLabel(iri, "2026_정리"))
        assertEquals("", Destinations.previewBaseLabel(null))
    }

    @Test
    fun customSources_fileAndSafLabelsAndKeys() {
        val drives = listOf(internalDrive(), usbDrive())
        val dir = File("/storage/emulated/0/DCIM/Camera")
        val fileSrc = CustomSources.fileSource(dir, drives)
        assertEquals(CustomSources.KIND_FILE, fileSrc.sourceKind)
        assertEquals("file:/storage/emulated/0/DCIM/Camera", fileSrc.key)
        assertEquals("내장 저장공간 › DCIM/Camera", fileSrc.label)

        val usbTree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A%EC%9B%90%EB%B3%B8%EC%98%81%EC%83%81"
        val safSrc = CustomSources.safSource(usbTree, drives)
        assertEquals(CustomSources.KIND_SAF, safSrc.sourceKind)
        assertEquals("saf:$usbTree", safSrc.key)
        assertEquals("USB 드라이브 › 원본영상", safSrc.label)
    }

    // -------------------- FolderSortEngine: custom source folder --------------------

    @Test
    fun folderSort_customSource_intoCustomNamedDest_andUndoRestores() {
        val base = tmp.newFolder("base_custom")
        val log = tmp.newFolder("logs_custom")
        val src = tmp.newFolder("my_source")
        val destRoot = tmp.newFolder("my_dest")
        File(src, "a.pdf").writeText("pdf")
        File(src, "b.jpg").writeText("jpg")
        File(src, "c.mp4").writeText("mp4")
        File(src, "sub").mkdirs()
        File(src, "sub/d.pdf").writeText("inside sub")
        File(src, ".hidden").writeText("h")
        File(src, "e.part").writeText("partial")

        val preview = FolderSortEngine.preview(
            base, log, download = false, kakao = false, screenshots = false, days = 30,
            destRoot = destRoot,
            destLabel = "내장 저장공간 › my_dest › 2026_정리",
            customSources = listOf(customFileSource(src)),
            customFolderName = "2026_정리"
        )
        assertTrue(preview.ok)
        assertFalse(preview.isSafDest)
        assertFalse(preview.hasSafSource)
        assertEquals("2026_정리", preview.customFolderName)
        assertEquals(3, preview.totalMoves)
        val res = preview.results.single()
        assertEquals("폴더 › my_source", res.uiLabel)
        assertEquals(1, res.skipped["하위 폴더"])
        assertEquals(1, res.skipped["숨김 파일"])
        assertEquals(1, res.skipped["임시/미완성 파일"])
        val dsts = res.moves.associate { File(it.src).name to it.dst }
        assertEquals(File(destRoot, "2026_정리/문서/a.pdf").path, dsts["a.pdf"])
        assertEquals(File(destRoot, "2026_정리/사진/b.jpg").path, dsts["b.jpg"])
        assertEquals(File(destRoot, "2026_정리/영상/c.mp4").path, dsts["c.mp4"])
        assertTrue(FolderSortEngine.summaryText(preview).contains("내장 저장공간 › my_dest › 2026_정리"))

        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertEquals(3, run.moved)
        assertNotNull(run.undoLogName)
        assertTrue(File(destRoot, "2026_정리/문서/a.pdf").exists())
        assertTrue(File(destRoot, "2026_정리/사진/b.jpg").exists())
        assertTrue(File(destRoot, "2026_정리/영상/c.mp4").exists())
        assertFalse(File(src, "a.pdf").exists())
        assertTrue(File(src, "sub/d.pdf").exists())

        // 되돌리기: 원래 대상 폴더로 복원
        val undo = UndoEngine.undo(log, null)
        assertTrue(undo.ok)
        assertEquals(3, undo.restored)
        assertTrue(File(src, "a.pdf").exists())
        assertTrue(File(src, "b.jpg").exists())
        assertTrue(File(src, "c.mp4").exists())
        assertFalse(File(destRoot, "2026_정리/문서/a.pdf").exists())
    }

    @Test
    fun folderSort_customSource_inPlaceWithCustomFolder_andSanitizedIllegalName() {
        val base = tmp.newFolder("base_custom2")
        val log = tmp.newFolder("logs_custom2")
        val src = tmp.newFolder("inplace_source")
        File(src, "report.pdf").writeText("pdf")
        File(src, "photo.jpg").writeText("jpg")

        val preview = FolderSortEngine.preview(
            base, log, download = false, kakao = false, screenshots = false, days = 30,
            customSources = listOf(customFileSource(src)),
            customFolderName = "2026/정리"
        )
        assertTrue(preview.ok)
        assertTrue(preview.isInPlace)
        assertEquals("2026_정리", preview.customFolderName)
        assertEquals(2, preview.totalMoves)
        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertEquals(2, run.moved)
        assertTrue(File(src, "2026_정리/문서/report.pdf").exists())
        assertTrue(File(src, "2026_정리/사진/photo.jpg").exists())
        assertFalse(File(src, "report.pdf").exists())

        val undo = UndoEngine.undo(log, null)
        assertTrue(undo.ok)
        assertEquals(2, undo.restored)
        assertTrue(File(src, "report.pdf").exists())
        assertTrue(File(src, "photo.jpg").exists())
    }

    @Test
    fun folderSort_multipleCustomSourcesAndBuiltIn_dedupeNamesWithCounter() {
        val base = tmp.newFolder("base_multi")
        val log = tmp.newFolder("logs_multi")
        val destRoot = tmp.newFolder("multi_dest")
        val srcA = tmp.newFolder("folderA")
        val srcB = tmp.newFolder("folderB")
        File(srcA, "same.pdf").writeText("from A")
        File(srcB, "same.pdf").writeText("from B")
        File(base, "Download").apply { mkdirs() }
        File(base, "Download/extra.pdf").writeText("from download")

        val preview = FolderSortEngine.preview(
            base, log, download = true, kakao = false, screenshots = false, days = 30,
            destRoot = destRoot,
            customSources = listOf(customFileSource(srcA), customFileSource(srcB)),
            customFolderName = "모음"
        )
        assertTrue(preview.ok)
        assertEquals(3, preview.totalMoves)
        val names = preview.results.flatMap { it.moves }.map { File(it.dst).name }.sorted()
        assertEquals(listOf("extra.pdf", "same.pdf", "same_1.pdf"), names)
        assertTrue(preview.results.flatMap { it.moves }.all {
            File(it.dst).parentFile?.path?.startsWith(File(destRoot, "모음").path) == true
        })

        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertEquals(3, run.moved)
        assertTrue(File(destRoot, "모음/문서/extra.pdf").exists())
        assertTrue(File(destRoot, "모음/문서/same.pdf").exists())
        assertTrue(File(destRoot, "모음/문서/same_1.pdf").exists())
    }

    @Test
    fun folderSort_screenshotsWithCustomFolder_goesUnderOldScreenshotFolderInsideCustomName() {
        val base = tmp.newFolder("base_shot")
        val log = tmp.newFolder("logs_shot")
        val destRoot = tmp.newFolder("shot_dest")
        val shots = File(base, "Pictures/Screenshots").apply { mkdirs() }
        val old = File(shots, "old.png").apply { writeText("old") }
        old.setLastModified(System.currentTimeMillis() - 40L * 24L * 3600L * 1000L)

        val preview = FolderSortEngine.preview(
            base, log, download = false, kakao = false, screenshots = true, days = 30,
            destRoot = destRoot,
            customFolderName = "2026_백업"
        )
        assertTrue(preview.ok)
        assertEquals(1, preview.totalMoves)
        assertEquals(
            File(destRoot, "2026_백업/오래된캡처/old.png").path,
            preview.results[0].moves[0].dst
        )
        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertTrue(File(destRoot, "2026_백업/오래된캡처/old.png").exists())
    }

    @Test
    fun folderSort_customSourceWithoutDest_inPlaceAndUndo() {
        val base = tmp.newFolder("base_inplace_custom")
        val log = tmp.newFolder("logs_inplace_custom")
        val src = tmp.newFolder("plain_source")
        File(src, "note.txt").writeText("txt")

        val preview = FolderSortEngine.preview(
            base, log, download = false, kakao = false, screenshots = false, days = 30,
            customSources = listOf(customFileSource(src))
        )
        assertTrue(preview.ok)
        assertTrue(preview.isInPlace)
        assertEquals(File(src, "문서/note.txt").path, preview.results[0].moves[0].dst)
        val run = FolderSortEngine.execute(preview, base, log)
        assertTrue(run.ok)
        assertTrue(File(src, "문서/note.txt").exists())
        assertFalse(File(src, "note.txt").exists())
    }

    @Test
    fun folderSort_previewFailsWhenNothingSelected() {
        val base = tmp.newFolder("base_empty")
        val log = tmp.newFolder("logs_empty")
        val preview = FolderSortEngine.preview(base, log, download = false, kakao = false, screenshots = false, days = 30)
        assertFalse(preview.ok)
        assertTrue(preview.error!!.contains("하나 이상"))
    }

    @Test
    fun folderSort_safCustomSource_withoutContextReportsAppOnlyWithNoCrash() {
        val base = tmp.newFolder("base_safsrc")
        val log = tmp.newFolder("logs_safsrc")
        val tree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A%EC%9B%90%EB%B3%B8%EC%98%81%EC%83%81"
        val safSrc = CustomSources.safSource(tree, listOf(internalDrive(), usbDrive()))
        val preview = FolderSortEngine.preview(
            base, log, download = false, kakao = false, screenshots = false, days = 30,
            destRoot = tmp.newFolder("safsrc_dest"),
            customSources = listOf(safSrc),
            customFolderName = "2026_정리"
        )
        assertTrue(preview.ok)
        assertTrue(preview.hasSafSource)
        assertTrue(preview.usesSafCopy)
        assertEquals(0, preview.totalMoves)
        val res = preview.results.single()
        assertTrue(res.unreadable)
        assertTrue(res.errors.first().contains("앱 화면"))
        // 안드로이드 Context 없이 실행하면 안전하게 실패 안내
        val run = FolderSortEngine.execute(preview, base, log)
        assertFalse(run.ok)
        assertTrue(run.error!!.contains("앱 화면"))
    }
}
