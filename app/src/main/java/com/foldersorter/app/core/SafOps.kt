package com.foldersorter.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.io.InputStream

/** SAF 원본 폴더의 바로 아래 항목 하나 */
data class SafSourceEntry(
    val uri: String,
    val name: String,
    val size: Long,
    val mtimeMs: Long,
    val isDirectory: Boolean
)

/** SAF(저장소 접근 프레임워크) tree URI 관련 도우미 — USB OTG 등에 사용 */
object SafOps {
    /** SAF 원본 폴더의 바로 아래 항목 목록. 접근할 수 없으면 null. */
    fun listSourceEntries(context: Context, treeUri: Uri): List<SafSourceEntry>? {
        val root = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (_: Exception) {
            null
        } ?: return null
        if (!root.isDirectory) return null
        val children = try {
            root.listFiles()
        } catch (_: Exception) {
            return null
        }
        val out = ArrayList<SafSourceEntry>()
        for (c in children) {
            val name = c.name ?: continue
            val isDir = try { c.isDirectory } catch (_: Exception) { false }
            val isFile = try { c.isFile } catch (_: Exception) { false }
            val size = try { c.length() } catch (_: Exception) { -1L }
            val mtime = try { c.lastModified() } catch (_: Exception) { 0L }
            out.add(SafSourceEntry(c.uri.toString(), name, size, mtime, isDir || !isFile))
        }
        return out
    }

    /** SAF 문서(파일)를 삭제합니다. 복사+검증이 끝난 뒤 원본 정리에만 사용합니다. */
    fun deleteDocument(context: Context, uri: Uri): Boolean {
        try {
            if (DocumentsContract.deleteDocument(context.contentResolver, uri)) return true
        } catch (_: Exception) {
        }
        return try {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        } catch (_: Exception) {
            false
        }
    }

    fun documentName(context: Context, uri: Uri): String {
        val name = try {
            DocumentFile.fromSingleUri(context, uri)?.name
        } catch (_: Exception) {
            null
        }
        if (!name.isNullOrBlank()) return name
        val seg = uri.lastPathSegment ?: return "파일"
        val decoded = try {
            java.net.URLDecoder.decode(seg.substringAfterLast('/').substringAfterLast(':'), "UTF-8")
        } catch (_: Exception) {
            seg
        }
        return decoded.ifBlank { "파일" }
    }

    fun persistPermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }

    fun treeDisplayName(context: Context, treeUri: Uri): String {
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val name = doc?.name
        if (!name.isNullOrBlank()) return name
        val id = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            ""
        }
        val part = id.substringAfterLast(':').substringAfterLast('/').substringAfterLast('%')
        return part.ifBlank { "USB" }
    }

    fun listChildrenSafe(doc: DocumentFile): List<DocumentFile> {
        return try {
            doc.listFiles().toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isSameTree(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return a.trimEnd('/') == b.trimEnd('/')
    }

    /** SAF 원본 tree 를 훑어 영상·사진 목록을 만듭니다. (이동은 지원하지 않고 복사 전용) */
    fun scanTree(
        context: Context,
        treeUri: Uri,
        options: VideoOptions,
        baseDir: File,
        logDir: File
    ): ScanResult {
        if (!options.includeVideos && !options.includePhotos) {
            return ScanResult(false, error = "찾을 항목이 없어요. '영상 포함'과 '사진 포함' 중 하나 이상을 골라 주세요.")
        }
        val root = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (_: Exception) {
            null
        } ?: return ScanResult(false, error = "선택한 폴더에 접근할 수 없어요. [SAF로 고르기]로 다시 골라 주세요.")
        if (!root.isDirectory) {
            return ScanResult(false, error = "고른 위치가 폴더가 아니에요.")
        }
        val rootName = Names.safeGroupName(root.name?.ifBlank { null } ?: treeDisplayName(context, treeUri))
        val minBytes = options.minMb.toLong() * 1024L * 1024L
        val files = ArrayList<MediaFile>()
        val warnings = ArrayList<String>()
        val seen = HashSet<String>()
        var skippedSmall = 0
        var skippedKind = 0
        val destTree = options.destTreeUri

        fun walk(doc: DocumentFile, relDirParts: List<String>) {
            val children = try {
                doc.listFiles().sortedBy { it.name ?: "" }
            } catch (e: Exception) {
                warnings.add("폴더를 읽을 수 없어요: ${relDirParts.joinToString("/")}")
                return
            }
            for (child in children) {
                val name = child.name ?: continue
                if (name.startsWith(".")) continue
                val isDir = try { child.isDirectory } catch (_: Exception) { false }
                if (isDir) {
                    if (Names.isRestrictedSubpath(relDirParts + name)) continue
                    if (destTree != null && isSameTree(child.uri.toString(), destTree)) continue
                    walk(child, relDirParts + name)
                    continue
                }
                val isFile = try { child.isFile } catch (_: Exception) { false }
                if (!isFile) continue
                if (MediaTypes.isIncomplete(name, MediaTypes.MEDIA_INCOMPLETE_SUFFIXES)) continue
                val kind = MediaTypes.mediaKind(name) ?: continue
                if (kind == MediaTypes.VIDEO_KIND && !options.includeVideos) {
                    skippedKind++
                    continue
                }
                if (kind == MediaTypes.PHOTO_KIND && !options.includePhotos) {
                    skippedKind++
                    continue
                }
                val size = try {
                    child.length()
                } catch (_: Exception) {
                    -1L
                }
                if (size < 0) {
                    warnings.add("파일을 볼 수 없어요: $name")
                    continue
                }
                if (size < minBytes) {
                    skippedSmall++
                    continue
                }
                val uriStr = child.uri.toString()
                if (!seen.add(uriStr)) continue
                val mtime = try { child.lastModified() } catch (_: Exception) { 0L }
                val location = Names.locationLabelFromParts(relDirParts, rootName)
                val destName = if (options.prefixLocation) Names.applyLocationPrefix(name, location) else name
                val rel = (relDirParts + name).joinToString("/")
                files.add(
                    MediaFile(
                        sourcePath = null,
                        sourceUri = uriStr,
                        displayPath = rel,
                        origName = name,
                        destName = destName,
                        size = size,
                        mtimeMs = mtime,
                        group = Grouping.makeGroup(options.groupBy, kind, rootName, location, mtime),
                        kind = kind,
                        location = location,
                        sourceLabel = rootName
                    )
                )
            }
        }

        try {
            walk(root, emptyList())
        } catch (e: SecurityException) {
            return ScanResult(false, error = "선택한 폴더를 읽을 권한이 없어요. [SAF로 고르기]로 다시 골라 주세요.")
        }

        files.sortBy { it.displayPath }
        val withNames = PreviewNames.assignPreviewNames(files)
        val groups = MediaScanner.buildGroups(withNames)
        val totalBytes = withNames.sumOf { it.size }
        val videos = withNames.filter { it.kind == MediaTypes.VIDEO_KIND }
        val photos = withNames.filter { it.kind == MediaTypes.PHOTO_KIND }
        val fat32 = MediaScanner.buildFat32List(withNames)
        val destFile: File? = options.destPath?.let { File(it) }
        val destFree: Long? = if (destFile != null) StorageMath.freeBytes(destFile) else null
        val fits: Boolean? = if (destFile != null && destFree != null && options.transferMode == "copy") {
            val margin = if (totalBytes > 0) Fat32.SPACE_SAFETY_MARGIN_BYTES else 0L
            destFree >= totalBytes + margin
        } else null

        return ScanResult(
            ok = true,
            files = withNames,
            skippedSmall = skippedSmall,
            skippedKind = skippedKind,
            warnings = warnings,
            groups = groups,
            fat32Files = fat32,
            totalBytes = totalBytes,
            totalVideos = videos.size,
            totalPhotos = photos.size,
            sourceLabel = rootName,
            sourceBasePath = null,
            sameDevice = if (destFile != null) false else null,
            destFree = destFree,
            fits = fits,
            cleanupRoots = emptyList(),
            supportsEmptyCleanup = false,
            skippableReasons = mapOf("작은 파일" to skippedSmall, "종류 제외" to skippedKind)
        )
    }

    fun hashUri(context: Context, uri: Uri, isCancelled: () -> Boolean = { false }, onChunk: ((Long) -> Unit)? = null): String? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileUtil.sha256Stream(input, isCancelled, onChunk)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun countTree(doc: DocumentFile, deadlineMs: Long = System.currentTimeMillis() + 5000L): Pair<Long, Int> {
        var bytes = 0L
        var count = 0
        fun walk(d: DocumentFile) {
            if (System.currentTimeMillis() > deadlineMs) return
            val children = listChildrenSafe(d)
            for (c in children) {
                val name = c.name ?: continue
                if (name.startsWith(".")) continue
                if (c.isDirectory) {
                    walk(c)
                } else if (c.isFile) {
                    count++
                    bytes += try { c.length() } catch (_: Exception) { 0L }
                }
            }
        }
        walk(doc)
        return bytes to count
    }

    /** SAF 문서 하나(폴더) 아래의 모든 파일을 펼칩니다. */
    fun collectFiles(doc: DocumentFile, relBase: String, warnings: MutableList<String>): List<SelectiveSourceFile> {
        val out = ArrayList<SelectiveSourceFile>()
        fun walk(d: DocumentFile, rel: String) {
            val children = try { d.listFiles().sortedBy { it.name ?: "" } } catch (_: Exception) {
                warnings.add("폴더를 읽을 수 없어요: $rel")
                return
            }
            for (c in children) {
                val name = c.name ?: continue
                if (name.startsWith(".")) continue
                val childRel = if (rel.isEmpty()) name else "$rel/$name"
                if (c.isDirectory) {
                    val parts = childRel.split('/')
                    if (Names.isRestrictedSubpath(parts)) {
                        warnings.add("건드리면 안 되는 폴더라 건너뛰었어요: $childRel")
                        continue
                    }
                    walk(c, childRel)
                } else if (c.isFile) {
                    if (MediaTypes.isIncomplete(name, MediaTypes.MEDIA_INCOMPLETE_SUFFIXES)) continue
                    val size = try { c.length() } catch (_: Exception) { 0L }
                    val mtime = try { c.lastModified() } catch (_: Exception) { 0L }
                    out.add(
                        SelectiveSourceFile(
                            sourceFile = null,
                            sourceUri = c.uri.toString(),
                            relPath = if (relBase.isEmpty()) childRel else "$relBase/$childRel",
                            name = name,
                            size = size,
                            mtimeMs = mtime,
                            kind = MediaTypes.selectiveKind(name)
                        )
                    )
                }
            }
        }
        walk(doc, "")
        return out
    }
}

/** SAF 목적지(USB OTG 등)에 복사 */
class SafDestTree(private val context: Context, private val treeUri: Uri) {
    private val resolver = context.contentResolver
    private val root: DocumentFile? = try {
        DocumentFile.fromTreeUri(context, treeUri)
    } catch (_: Exception) {
        null
    }

    val isUsable: Boolean get() = root != null && root.isDirectory

    private fun wrap(uri: Uri): DocumentFile? {
        return DocumentFile.fromTreeUri(context, uri) ?: DocumentFile.fromSingleUri(context, uri)
    }

    fun ensureDir(relDir: String): DocumentFile? {
        var cur = root ?: return null
        if (!cur.isDirectory) return null
        for (seg in relDir.split('/').filter { it.isNotEmpty() }) {
            val safeSeg = Names.safeGroupName(seg)
            val children = try { cur.listFiles() } catch (_: Exception) { null } ?: return null
            var child = children.firstOrNull { it.isDirectory && it.name == safeSeg }
            if (child == null) {
                val uri = try {
                    DocumentsContract.createDocument(resolver, cur.uri, DocumentsContract.Document.MIME_TYPE_DIR, safeSeg)
                } catch (_: Exception) {
                    null
                } ?: return null
                child = wrap(uri)
            }
            cur = child ?: return null
        }
        return cur
    }

    private fun deleteDoc(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
            try {
                DocumentFile.fromSingleUri(context, uri)?.delete()
            } catch (_: Exception) {
            }
        }
    }

    fun hashDoc(uri: Uri, isCancelled: () -> Boolean): String? {
        return try {
            resolver.openInputStream(uri)?.use { FileUtil.sha256Stream(it, isCancelled) }
        } catch (_: Exception) {
            null
        }
    }

    data class CopyOutcome(
        val destUri: String?,
        val destName: String?,
        val duplicate: Boolean,
        val verified: Boolean,
        val sha256: String?,
        val action: String,           // copied | duplicate_skipped | failed | cancelled
        val error: String? = null,
        val cancelled: Boolean = false,
        val retryNameConflict: Boolean = false
    )

    /**
     * 원본을 SAF 목적지 폴더(relDir)에 복사+검증합니다.
     * 이름이 겹치면 내용이 같을 때는 건너뛰고(duplicate), 다르면 _1, _2 ... 를 붙입니다.
     */
    fun copyFile(
        relDir: String,
        fileName: String,
        srcSize: Long,
        srcShaProvider: () -> String?,
        openInput: () -> InputStream?,
        isCancelled: () -> Boolean,
        onStep: (String) -> Unit,
        onResetProgress: (Long) -> Unit,
        onProgress: (Long) -> Unit
    ): CopyOutcome {
        val dir = ensureDir(relDir)
            ?: return CopyOutcome(null, null, false, false, null, "failed", "저장 위치에 폴더를 만들 수 없어요: ${relDir.ifEmpty { "." }}")
        val children = try { dir.listFiles().toList() } catch (_: Exception) { emptyList() }
        val (stem, suffix) = Names.splitExt(fileName)
        var chosenName: String? = null
        var srcSha: String? = null
        var n = 0
        while (true) {
            val cand = if (n == 0) fileName else "${stem}_$n$suffix"
            val existing = children.firstOrNull { it.isFile && it.name == cand }
            if (existing == null) {
                chosenName = cand
                break
            }
            val exSize = try { existing.length() } catch (_: Exception) { -1L }
            if (exSize == srcSize) {
                onStep("이미 있는 파일과 비교 중...")
                onResetProgress(0)
                if (srcSha == null) {
                    srcSha = srcShaProvider()
                    if (srcSha == null && isCancelled()) {
                        return CopyOutcome(null, null, false, false, null, "cancelled", null, cancelled = true)
                    }
                }
                val candSha = hashDoc(existing.uri, isCancelled)
                if (candSha == null && isCancelled()) {
                    return CopyOutcome(null, null, false, false, null, "cancelled", null, cancelled = true)
                }
                if (srcSha != null && candSha == srcSha) {
                    return CopyOutcome(existing.uri.toString(), cand, true, true, candSha, "duplicate_skipped")
                }
            }
            n++
        }
        val destName = chosenName!!
        onStep("복사 중...")
        onResetProgress(0)
        val createdUri: Uri? = try {
            DocumentsContract.createDocument(resolver, dir.uri, "application/octet-stream", destName)
        } catch (_: Exception) {
            null
        }
        if (createdUri == null) {
            return CopyOutcome(null, destName, false, false, null, "failed", "저장 위치에 파일을 만들 수 없어요: $destName")
        }
        var docUri: Uri = createdUri
        // SAF 제공자가 이름을 바꿔 만들었으면 원래 이름으로 되돌리기 시도
        try {
            val actualName = DocumentFile.fromSingleUri(context, docUri)?.name
            if (actualName != null && actualName != destName) {
                val renamed = DocumentsContract.renameDocument(resolver, docUri, destName)
                if (renamed != null) docUri = renamed
            }
        } catch (_: Exception) {
        }

        var copiedBytes = 0L
        var copySha: String? = null
        try {
            val input = openInput()
            if (input == null) {
                deleteDoc(docUri)
                return CopyOutcome(docUri.toString(), destName, false, false, null, "failed", "원본 파일을 열 수 없어요: $destName")
            }
            input.use { inp ->
                val out = resolver.openOutputStream(docUri, "w")
                if (out == null) {
                    deleteDoc(docUri)
                    return CopyOutcome(docUri.toString(), destName, false, false, null, "failed", "저장 위치에 쓸 수 없어요: $destName")
                }
                out.use { o ->
                    copySha = FileUtil.copyAndHash(inp, o, isCancelled) { chunk ->
                        copiedBytes += chunk
                        onProgress(chunk)
                    }
                }
            }
        } catch (e: Exception) {
            deleteDoc(docUri)
            return CopyOutcome(docUri.toString(), destName, false, false, null, "failed", describeError(e, srcSize))
        }
        if (copySha == null) {
            deleteDoc(docUri)
            return CopyOutcome(null, null, false, false, null, "cancelled", null, cancelled = true)
        }

        onStep("SHA-256 검증 중...")
        onResetProgress(srcSize)
        val doc = DocumentFile.fromSingleUri(context, docUri)
        val dstSize = try { doc?.length() ?: -1L } catch (_: Exception) { -1L }
        val dstSha = hashDoc(docUri, isCancelled)
        if (dstSha == null && isCancelled()) {
            deleteDoc(docUri)
            return CopyOutcome(null, null, false, false, null, "cancelled", null, cancelled = true)
        }
        if (copiedBytes != srcSize || dstSize != srcSize || dstSha == null || dstSha != copySha) {
            deleteDoc(docUri)
            return CopyOutcome(
                docUri.toString(), destName, false, false, null, "failed",
                "검증 실패: 원본(${srcSize} bytes)과 복사본(${dstSize} bytes)이 달라 복사본을 지우고 원본은 그대로 두었어요."
            )
        }
        return CopyOutcome(docUri.toString(), destName, false, true, dstSha, "copied")
    }

    private fun describeError(e: Exception, size: Long): String {
        val raw = "${e.message ?: e.javaClass.simpleName}"
        val low = raw.lowercase()
        if (low.contains("enospc") || low.contains("no space") || low.contains("space")) {
            return "저장 공간이 부족해요. ($raw)"
        }
        var msg = "$raw"
        if (Fat32.isRisk(size)) {
            msg += " — 4GB 이상 파일은 FAT32 USB에 넣을 수 없어요. USB를 exFAT로 포맷해 주세요."
        }
        return msg
    }
}
