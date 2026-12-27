package com.foldersorter.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Calendar

class CoreLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun timeOf(year: Int, month1: Int, day: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(year, month1 - 1, day, 12, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    // -------------------- Names --------------------

    @Test
    fun safeGroupName_replacesInvalidCharacters() {
        assertEquals("a_b_c", Names.safeGroupName("a:b*c"))
        assertEquals("기타", Names.safeGroupName("   "))
        assertEquals("기타", Names.safeGroupName(".."))
        assertEquals("DJI Album", Names.safeGroupName("  DJI   Album  "))
        assertEquals("x", Names.safeGroupName("x. "))
    }

    @Test
    fun buildLocationLabel_matchesPythonRules() {
        val base = "/storage/emulated/0"
        assertEquals("DJI Album", Names.buildLocationLabel("$base/DCIM/DJI Album/clip.mp4", base, "DCIM"))
        assertEquals("Trip_Jeju", Names.buildLocationLabel("$base/DCIM/Trip/Jeju/a.mp4", base, "DCIM"))
        assertEquals("DCIM", Names.buildLocationLabel("$base/DCIM/a.mp4", base, "DCIM"))
        assertEquals("Download", Names.buildLocationLabel("$base/Download/a.jpg", base, "Download"))
    }

    @Test
    fun buildLocationLabelFromRoot_usesFolderPathOrRootName() {
        val root = "/storage/1A2B-3C4D"
        assertEquals("Trip_Jeju", Names.buildLocationLabelFromRoot("$root/Trip/Jeju/a.mp4", root))
        assertEquals("1A2B-3C4D", Names.buildLocationLabelFromRoot("$root/a.mp4", root))
    }

    @Test
    fun cleanLocationLabel_stripsOrganizedPrefixes() {
        assertEquals("Camera", Names.cleanLocationLabel("사진_2026-04_Camera"))
        assertEquals("DJI Album", Names.cleanLocationLabel("영상_2026-07_DJI Album"))
        assertEquals("", Names.cleanLocationLabel("2026-06"))
        assertEquals("", Names.cleanLocationLabel("사진_2026-04_사진"))
        assertEquals("", Names.cleanLocationLabel("영상"))
    }

    @Test
    fun applyLocationPrefix_doesNotDuplicate() {
        assertEquals("Camera_IMG_1.jpg", Names.applyLocationPrefix("IMG_1.jpg", "사진/2026-04_Camera"))
        assertEquals("Camera_IMG_1.jpg", Names.applyLocationPrefix("Camera_IMG_1.jpg", "사진/2026-04_Camera"))
        assertEquals("vid.mp4", Names.applyLocationPrefix("vid.mp4", "2026-06"))
        assertEquals("DJI Album_a.mp4", Names.applyLocationPrefix("a.mp4", "2026-07_DJI Album"))
    }

    @Test
    fun uniqueDestination_appendsCounter() {
        val dir = tmp.newFolder("dest")
        val dest = File(dir, "a.txt")
        assertEquals(dest.path, Names.uniqueDestination(dest).path)
        dest.writeText("one")
        val second = Names.uniqueDestination(dest)
        assertEquals(File(dir, "a_1.txt").path, second.path)
        second.writeText("two")
        val third = Names.uniqueDestination(dest)
        assertEquals(File(dir, "a_2.txt").path, third.path)
    }

    // -------------------- MediaTypes --------------------

    @Test
    fun classify_byExtension() {
        assertEquals("문서", MediaTypes.classify("report.pdf"))
        assertEquals("사진", MediaTypes.classify("photo.JPG"))
        assertEquals("영상", MediaTypes.classify("clip.mp4"))
        assertEquals("음악", MediaTypes.classify("song.flac"))
        assertEquals("압축", MediaTypes.classify("pack.zip"))
        assertEquals("설치파일", MediaTypes.classify("app.apk"))
        assertEquals("기타", MediaTypes.classify("noext"))
        assertEquals("기타", MediaTypes.classify(".nomedia"))
        assertEquals("기타", MediaTypes.classify("app.apk", MediaTypes.KAKAO_CATEGORIES))
    }

    @Test
    fun mediaKind_andIncomplete() {
        assertEquals("영상", MediaTypes.mediaKind("a.MOV"))
        assertEquals("사진", MediaTypes.mediaKind("b.heic"))
        assertEquals(null, MediaTypes.mediaKind("c.pdf"))
        assertTrue(MediaTypes.isIncomplete("video.mp4.crdownload"))
        assertTrue(MediaTypes.isIncomplete("video.mp4.copying", MediaTypes.MEDIA_INCOMPLETE_SUFFIXES))
        assertFalse(MediaTypes.isIncomplete("video.mp4"))
    }

    // -------------------- Grouping --------------------

    @Test
    fun makeGroup_allModes() {
        val t = timeOf(2026, 7, 15)
        assertEquals("영상/2026-07", Grouping.makeGroup("month", "영상", "DCIM", "DJI Album", t))
        assertEquals("영상/2026-07_DJI Album", Grouping.makeGroup("month_location", "영상", "DCIM", "DJI Album", t))
        assertEquals("사진/Camera", Grouping.makeGroup("location", "사진", "DCIM", "사진_2026-04_Camera", t))
        assertEquals("영상/2026", Grouping.makeGroup("year", "영상", "DCIM", "", t))
        assertEquals("영상/DCIM", Grouping.makeGroup("source", "영상", "DCIM", "", t))
    }

    // -------------------- FAT32 --------------------

    @Test
    fun fat32Boundary_isExactly4GiB() {
        assertTrue(Fat32.isRisk(4L * 1024L * 1024L * 1024L))
        assertFalse(Fat32.isRisk(4L * 1024L * 1024L * 1024L - 1L))
        assertEquals("4.00 GB", Formatting.formatSize(4L * 1024L * 1024L * 1024L))
        assertEquals("100MB", Formatting.mbLabel(100))
        assertEquals("1GB", Formatting.mbLabel(1024))
    }

    // -------------------- PreviewNames --------------------

    @Test
    fun previewNames_addCounterWhenSameGroup() {
        val rec = MediaFile(
            sourcePath = "/tmp/a.mp4", sourceUri = null, displayPath = "a.mp4",
            origName = "a.mp4", destName = "a.mp4", size = 10, mtimeMs = timeOf(2026, 7, 1),
            group = "영상/2026-07", kind = "영상", location = "DCIM", sourceLabel = "DCIM"
        )
        val other = rec.copy(sourcePath = "/tmp2/a.mp4", displayPath = "a.mp4", origName = "a.mp4", destName = "a.mp4")
        val otherGroup = rec.copy(sourcePath = "/tmp/c.mp4", displayPath = "c.mp4", group = "영상/2026-08")
        val out = PreviewNames.assignPreviewNames(listOf(rec, other, otherGroup))
        assertEquals("a.mp4", out[0].previewName)
        assertEquals("a_1.mp4", out[1].previewName)
        assertEquals("a.mp4", out[2].previewName)
    }

    // -------------------- UndoJson --------------------

    @Test
    fun undoJson_roundTrip_videoMove() {
        val data = UndoData(
            createdAt = "2026-12-27T10:00:00",
            status = "active",
            kind = "video_move",
            baseDir = "/storage/emulated/0",
            sourceMode = "phone",
            sourceRoot = null,
            targets = listOf("영상·사진"),
            moves = mutableListOf(
                UndoMove("/a/x.mp4", "/b/x.mp4", "영상·사진", "영상/2026-07", 123L, 999L, "moved"),
                UndoMove("/a/y.jpg", "/b/y.jpg", "영상·사진", "사진/2026-07", 456L, 888L, "moved")
            ),
            removedDirs = mutableListOf("/a/old"),
            errorCount = 1
        )
        val text = UndoJson.toText(data)
        val obj = JSONObject(text)
        assertEquals("video_move", obj.getString("kind"))
        assertEquals(2, obj.getJSONArray("moves").length())
        val parsed = UndoJson.fromText(text)
        assertEquals("video_move", parsed.kind)
        assertEquals(2, parsed.moves.size)
        assertEquals("/a/x.mp4", parsed.moves[0].src)
        assertEquals("/b/x.mp4", parsed.moves[0].dst)
        assertEquals(123L, parsed.moves[0].size)
        assertEquals(999L, parsed.moves[0].mtimeNs)
        assertEquals(listOf("/a/old"), parsed.removedDirs)
        assertEquals(listOf("영상·사진"), parsed.targets)
        assertEquals(1, parsed.errorCount)
    }

    @Test
    fun undoJson_sortLog_omitsVideoFieldsAndSupportsSummary() {
        val data = UndoData(
            createdAt = "2026-12-27T11:00:00",
            status = "undone",
            baseDir = "/storage/emulated/0",
            targets = listOf("Download"),
            moves = mutableListOf(UndoMove("/d/a.pdf", "/d/문서/a.pdf", "Download", "문서", 5L, 7L, "restored")),
            undoneAt = "2026-12-27T11:05:00",
            undoSummary = mapOf("restored" to 1, "renamed" to 0, "missing" to 0, "dirs_recreated" to 0)
        )
        val obj = JSONObject(UndoJson.toText(data))
        assertFalse(obj.has("kind"))
        assertFalse(obj.has("source_mode"))
        val parsed = UndoJson.fromText(obj.toString())
        assertEquals(null, parsed.kind)
        assertEquals("undone", parsed.status)
        assertEquals("restored", parsed.moves[0].result)
        assertEquals(1, parsed.undoSummary?.get("restored"))
    }

    // -------------------- FolderSortEngine + UndoEngine --------------------

    @Test
    fun folderSort_previewRunUndo_restoresTree() {
        val base = tmp.newFolder("base")
        val log = tmp.newFolder("logs")
        val download = File(base, "Download").apply { mkdirs() }
        File(download, "a.pdf").writeText("pdf")
        File(download, "b.jpg").writeText("jpg")
        File(download, "c.zip").writeText("zip")
        File(download, ".hidden").writeText("h")
        File(download, "d.part").writeText("partial")
        File(download, "sub").mkdirs()
        File(download, "sub/e.mp4").writeText("mp4")
        val shots = File(base, "Pictures/Screenshots").apply { mkdirs() }
        val oldShot = File(shots, "old.png").apply { writeText("old") }
        val newShot = File(shots, "new.png").apply { writeText("new") }
        val t = timeOf(2026, 7, 15)
        val now = System.currentTimeMillis()
        oldShot.setLastModified(now - 40L * 24L * 3600L * 1000L)
        newShot.setLastModified(now)

        val preview = FolderSortEngine.preview(base, log, download = true, kakao = false, screenshots = true, days = 30, nowMs = now)
        assertTrue(preview.ok)
        assertEquals(4, preview.totalMoves)
        val dlRes = preview.results.first { it.key == "download" }
        assertEquals(1, dlRes.skipped["숨김 파일"])
        assertEquals(1, dlRes.skipped["임시/미완성 파일"])
        assertEquals(1, dlRes.skipped["하위 폴더"])
        val shotRes = preview.results.first { it.key == "screenshots" }
        assertEquals(1, shotRes.stayCount)

        val runResult = FolderSortEngine.execute(preview, base, log)
        assertTrue(runResult.ok)
        assertEquals(4, runResult.moved)
        assertNotNull(runResult.undoLogName)
        assertTrue(File(download, "문서/a.pdf").exists())
        assertTrue(File(download, "사진/b.jpg").exists())
        assertTrue(File(download, "압축/c.zip").exists())
        assertTrue(File(shots, "오래된캡처/old.png").exists())
        assertTrue(newShot.exists())
        assertFalse(File(download, "a.pdf").exists())

        val undo = UndoEngine.undo(log, null)
        assertTrue(undo.ok)
        assertEquals(4, undo.restored)
        assertTrue(File(download, "a.pdf").exists())
        assertTrue(File(download, "b.jpg").exists())
        assertTrue(File(download, "c.zip").exists())
        assertTrue(oldShot.exists())
        assertFalse(File(download, "문서/a.pdf").exists())
        // 이미 되돌린 기록은 다시 되돌리지 않음
        val again = UndoEngine.undo(log, null)
        assertTrue(again.alreadyUndone)
    }

    // -------------------- MediaScanner --------------------

    @Test
    fun mediaScanner_phoneMode_groupsAndLocations() {
        val base = tmp.newFolder("phone")
        val log = tmp.newFolder("phone_logs")
        val t = timeOf(2026, 7, 15)
        val dji = File(base, "DCIM/DJI Album").apply { mkdirs() }
        File(dji, "clip.mp4").apply { writeText("v"); setLastModified(t) }
        val shots = File(base, "Pictures/Screenshots").apply { mkdirs() }
        File(shots, "shot.jpg").apply { writeText("p"); setLastModified(t) }
        val dl = File(base, "Download").apply { mkdirs() }
        File(dl, "movie.mp4").apply { writeText("v2"); setLastModified(t) }
        File(dl, ".nomedia").writeText("")
        File(dl, "temp.mp4.part").writeText("x")

        val opts = VideoOptions(
            sourceMode = "phone", sourceRoot = null, sourceRootName = "휴대폰",
            destPath = null, destTreeUri = null, destLabel = "",
            groupBy = Grouping.GROUP_MONTH, minMb = 0,
            includeVideos = true, includePhotos = true,
            prefixLocation = false, removeEmptyDirs = true,
            transferMode = "move", deleteOriginal = false
        )
        val res = MediaScanner.scan(opts, base, log)
        assertTrue(res.ok)
        assertEquals(3, res.totalCount)
        assertEquals(2, res.totalVideos)
        assertEquals(1, res.totalPhotos)
        val clip = res.files.first { it.origName == "clip.mp4" }
        assertEquals("영상/2026-07", clip.group)
        assertEquals("DJI Album", clip.location)
        assertEquals("shot.jpg", res.files.first { it.origName == "shot.jpg" }.destName)
        assertTrue(res.groups.any { it.group == "영상/2026-07" && it.count == 2 })
        assertTrue(res.groups.any { it.group == "사진/2026-07" && it.count == 1 })

        // 파일명 앞 위치 붙이기
        val optsPrefix = opts.copy(prefixLocation = true)
        val resPrefix = MediaScanner.scan(optsPrefix, base, log)
        assertEquals("DJI Album_clip.mp4", resPrefix.files.first { it.origName == "clip.mp4" }.destName)
    }

    @Test
    fun mediaScanner_rootFile_stripsOrganizedPrefixes() {
        val base = tmp.newFolder("phone2")
        val log = tmp.newFolder("phone2_logs")
        val root = tmp.newFolder("camera_root")
        val t = timeOf(2026, 4, 10)
        val sortedDir = File(root, "사진/2026-04_Camera").apply { mkdirs() }
        File(sortedDir, "IMG_1.jpg").apply { writeText("img"); setLastModified(t) }

        val opts = VideoOptions(
            sourceMode = "root_file", sourceRoot = root.absolutePath, sourceRootName = root.name,
            destPath = null, destTreeUri = null, destLabel = "",
            groupBy = Grouping.GROUP_MONTH_LOCATION, minMb = 0,
            includeVideos = true, includePhotos = true,
            prefixLocation = true, removeEmptyDirs = false,
            transferMode = "move", deleteOriginal = false
        )
        val res = MediaScanner.scan(opts, base, log)
        assertTrue(res.ok)
        assertEquals(1, res.totalCount)
        val f = res.files[0]
        assertEquals("Camera_IMG_1.jpg", f.destName)
        assertEquals("사진/2026-04_Camera", f.group)
    }

    @Test
    fun mediaScanner_minSizeAndIncludeFilter() {
        val base = tmp.newFolder("phone3")
        val log = tmp.newFolder("phone3_logs")
        val dcim = File(base, "DCIM").apply { mkdirs() }
        File(dcim, "v.mp4").writeBytes(ByteArray(2048))
        File(dcim, "p.jpg").writeBytes(ByteArray(2048))
        val t = timeOf(2026, 7, 15)

        val opts = VideoOptions(
            sourceMode = "phone", sourceRoot = null, sourceRootName = "휴대폰",
            destPath = null, destTreeUri = null, destLabel = "",
            groupBy = Grouping.GROUP_MONTH, minMb = 0,
            includeVideos = true, includePhotos = false,
            prefixLocation = false, removeEmptyDirs = false,
            transferMode = "move", deleteOriginal = false
        )
        val res = MediaScanner.scan(opts, base, log)
        assertEquals(1, res.totalCount)
        assertEquals("v.mp4", res.files[0].origName)
        assertEquals(1, res.skippedKind)

        // 3MB 이상만
        val optsBig = opts.copy(minMb = 3, includePhotos = true)
        val resBig = MediaScanner.scan(optsBig, base, log)
        assertEquals(0, resBig.totalCount)
        assertEquals(2, resBig.skippedSmall)
    }
}
