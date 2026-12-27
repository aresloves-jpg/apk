package com.foldersorter.app.core

import java.io.File

/** 영상·사진 파일 스캔 (File 기반: 휴대폰 전체 / 직접 지정한 폴더) */
object MediaScanner {
    const val LARGEST_PREVIEW = 15
    const val FAT32_LIST_LIMIT = 40
    const val EMPTY_DIR_LIST_LIMIT = 60

    fun scan(options: VideoOptions, baseDir: File, logDir: File): ScanResult {
        if (!options.includeVideos && !options.includePhotos) {
            return ScanResult(false, error = "찾을 항목이 없어요. '영상 포함'과 '사진 포함' 중 하나 이상을 골라 주세요.")
        }
        return when (options.sourceMode) {
            "phone" -> scanPhone(options, baseDir, logDir)
            "root_file" -> scanRootFile(options, baseDir, logDir)
            else -> ScanResult(false, error = "지원하지 않는 원본 방식이에요.")
        }
    }

    private fun scanPhone(options: VideoOptions, baseDir: File, logDir: File): ScanResult {
        val destDir: File? = options.destPath?.let { File(it) }
        val minBytes = options.minMb.toLong() * 1024L * 1024L
        val files = ArrayList<MediaFile>()
        val warnings = ArrayList<String>()
        val missing = ArrayList<String>()
        var skippedSmall = 0
        var skippedKind = 0
        var skippedIncomplete = 0
        val seenReal = HashSet<String>()
        val cleanupRoots = ArrayList<File>()

        if (destDir != null && Names.isWithin(destDir.path, baseDir.path)) {
            // dest 가 아주 위쪽이면 정리 불가 (baseDir 자체 등) — 저장 검증에서 걸러짐
        }

        for (sourceName in MediaTypes.VIDEO_SOURCES) {
            val root = File(baseDir, sourceName)
            if (!root.isDirectory) {
                missing.add(sourceName)
                continue
            }
            cleanupRoots.add(root)
            if (destDir != null && (Names.isSamePath(root.path, destDir.path) || Names.isWithin(root.path, destDir.path))) {
                warnings.add("원본 폴더가 저장 위치 안에 있어 건너뜁니다: ${root.path}")
                continue
            }
            walk(
                dir = root,
                sourceLabel = sourceName,
                baseForLocation = baseDir.path,
                locationModeBaseDir = true,
                rootDir = root,
                sourceBase = baseDir,
                destDir = destDir,
                logDir = logDir,
                minBytes = minBytes,
                options = options,
                files = files,
                warnings = warnings,
                seenReal = seenReal,
                skippedSmall = { skippedSmall += it },
                skippedKind = { skippedKind += it },
                skippedIncomplete = { skippedIncomplete += it }
            )
        }

        files.sortBy { it.sourcePath ?: it.displayPath }
        val withNames = PreviewNames.assignPreviewNames(files)
        val groups = buildGroups(withNames)
        val totalBytes = withNames.sumOf { it.size }
        val videos = withNames.filter { it.kind == MediaTypes.VIDEO_KIND }
        val photos = withNames.filter { it.kind == MediaTypes.PHOTO_KIND }
        val fat32 = buildFat32List(withNames)
        val movedSources = withNames.mapNotNull { it.sourcePath }
        val emptyDirs = previewEmptySourceDirs(cleanupRoots, baseDir, destDir, logDir, movedSources, warnings)

        val sameDevice: Boolean? = if (destDir != null) {
            StorageMath.sameDevice(baseDir, destDir)
        } else null
        val destFree: Long? = if (destDir != null) StorageMath.freeBytes(destDir) else null
        val fits: Boolean? = if (destDir != null && destFree != null && options.transferMode == "copy") {
            val margin = if (totalBytes > 0) Fat32.SPACE_SAFETY_MARGIN_BYTES else 0L
            destFree >= totalBytes + margin
        } else null

        return ScanResult(
            ok = true,
            files = withNames,
            skippedSmall = skippedSmall,
            skippedKind = skippedKind,
            missingSources = missing,
            warnings = warnings,
            groups = groups,
            fat32Files = fat32,
            emptyDirs = emptyDirs.map { it.path },
            totalBytes = totalBytes,
            totalVideos = videos.size,
            totalPhotos = photos.size,
            sourceLabel = "휴대폰",
            sourceBasePath = baseDir.path,
            sameDevice = sameDevice,
            destFree = destFree,
            fits = fits,
            cleanupRoots = cleanupRoots.map { it.path },
            supportsEmptyCleanup = true,
            skippableReasons = mapOf("작은 파일" to skippedSmall, "종류 제외" to skippedKind)
        )
    }

    private fun scanRootFile(options: VideoOptions, baseDir: File, logDir: File): ScanResult {
        val rawRoot = options.sourceRoot
            ?: return ScanResult(false, error = "정리할 폴더를 골라 주세요.")
        val root = File(rawRoot)
        if (!root.isDirectory) {
            return ScanResult(false, error = "정리할 폴더를 찾을 수 없어요: $rawRoot — USB가 연결되어 있는지, 경로가 맞는지 확인해 주세요.")
        }
        if (Names.isSamePath(root.path, logDir.path) || Names.isWithin(root.path, logDir.path) || Names.isWithin(logDir.path, root.path)) {
            return ScanResult(false, error = "기록(로그) 폴더는 정리할 수 없어요. 다른 폴더를 골라 주세요.")
        }
        if (Names.isSamePath(root.path, baseDir.path)) {
            return ScanResult(false, error = "휴대폰 전체 폴더 자체는 '직접 폴더 지정'으로 정리할 수 없어요. '휴대폰 전체'를 고르거나 하위 폴더를 골라 주세요.")
        }
        if (!root.canRead()) {
            return ScanResult(false, error = "정리할 폴더를 읽을 수 없어요(권한): $rawRoot")
        }

        val destDir: File? = options.destPath?.let { File(it) }
        val minBytes = options.minMb.toLong() * 1024L * 1024L
        val files = ArrayList<MediaFile>()
        val warnings = ArrayList<String>()
        var skippedSmall = 0
        var skippedKind = 0
        var skippedIncomplete = 0
        val seenReal = HashSet<String>()
        val rootName = Names.safeGroupName(root.name.ifEmpty { "루트" })

        walk(
            dir = root,
            sourceLabel = rootName,
            baseForLocation = root.path,
            locationModeBaseDir = false,
            rootDir = root,
            sourceBase = root,
            destDir = destDir,
            logDir = logDir,
            minBytes = minBytes,
            options = options,
            files = files,
            warnings = warnings,
            seenReal = seenReal,
            skippedSmall = { skippedSmall += it },
            skippedKind = { skippedKind += it },
            skippedIncomplete = { skippedIncomplete += it }
        )

        files.sortBy { it.sourcePath ?: it.displayPath }
        val withNames = PreviewNames.assignPreviewNames(files)
        val groups = buildGroups(withNames)
        val totalBytes = withNames.sumOf { it.size }
        val videos = withNames.filter { it.kind == MediaTypes.VIDEO_KIND }
        val photos = withNames.filter { it.kind == MediaTypes.PHOTO_KIND }
        val fat32 = buildFat32List(withNames)
        val cleanupRoots = listOf(root)
        val movedSources = withNames.mapNotNull { it.sourcePath }
        val emptyDirs = previewEmptySourceDirs(cleanupRoots, baseDir, destDir, logDir, movedSources, warnings)

        val sameDevice: Boolean? = if (destDir != null) StorageMath.sameDevice(root, destDir) else null
        val destFree: Long? = if (destDir != null) StorageMath.freeBytes(destDir) else null
        val fits: Boolean? = if (destDir != null && destFree != null && options.transferMode == "copy") {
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
            emptyDirs = emptyDirs.map { it.path },
            totalBytes = totalBytes,
            totalVideos = videos.size,
            totalPhotos = photos.size,
            sourceLabel = rootName,
            sourceBasePath = root.path,
            sameDevice = sameDevice,
            destFree = destFree,
            fits = fits,
            cleanupRoots = cleanupRoots.map { it.path },
            supportsEmptyCleanup = true,
            skippableReasons = mapOf("작은 파일" to skippedSmall, "종류 제외" to skippedKind)
        )
    }

    private fun walk(
        dir: File,
        sourceLabel: String,
        baseForLocation: String,
        locationModeBaseDir: Boolean,
        rootDir: File,
        sourceBase: File,
        destDir: File?,
        logDir: File,
        minBytes: Long,
        options: VideoOptions,
        files: MutableList<MediaFile>,
        warnings: MutableList<String>,
        seenReal: MutableSet<String>,
        skippedSmall: (Int) -> Unit,
        skippedKind: (Int) -> Unit,
        skippedIncomplete: (Int) -> Unit
    ) {
        val entries = dir.listFiles()
        if (entries == null) {
            if (!dir.canRead()) {
                warnings.add("폴더를 읽을 수 없습니다(권한): ${dir.path}")
            }
            return
        }
        // 먼저 하위 폴더 재귀 (이름 순)
        for (ent in entries.sortedBy { it.name }) {
            if (ent.name.startsWith(".")) continue
            if (FileUtil.isSymlink(ent)) continue
            if (!ent.isDirectory) continue
            if (destDir != null && Names.isWithin(ent.path, destDir.path)) continue
            if (Names.isWithin(ent.path, logDir.path)) continue
            if (Names.isSamePath(ent.path, logDir.path)) continue
            val rel = Names.relativePath(ent.path, rootDir.path)
            if (rel != null && Names.isRestrictedSubpath(rel.split('/'))) continue
            walk(
                dir = ent,
                sourceLabel = sourceLabel,
                baseForLocation = baseForLocation,
                locationModeBaseDir = locationModeBaseDir,
                rootDir = rootDir,
                sourceBase = sourceBase,
                destDir = destDir,
                logDir = logDir,
                minBytes = minBytes,
                options = options,
                files = files,
                warnings = warnings,
                seenReal = seenReal,
                skippedSmall = skippedSmall,
                skippedKind = skippedKind,
                skippedIncomplete = skippedIncomplete
            )
        }
        // 파일 처리
        for (ent in entries.sortedBy { it.name }) {
            val name = ent.name
            if (name.startsWith(".")) continue
            if (FileUtil.isSymlink(ent)) continue
            if (ent.isDirectory) continue
            if (!ent.isFile) continue
            if (MediaTypes.isIncomplete(name, MediaTypes.MEDIA_INCOMPLETE_SUFFIXES)) {
                skippedIncomplete(1)
                continue
            }
            val ext = MediaTypes.extensionOf(name)
            val kind = MediaTypes.mediaKindForExtension(ext) ?: continue
            if (kind == MediaTypes.VIDEO_KIND && !options.includeVideos) {
                skippedKind(1)
                continue
            }
            if (kind == MediaTypes.PHOTO_KIND && !options.includePhotos) {
                skippedKind(1)
                continue
            }
            if (destDir != null && Names.isWithin(ent.path, destDir.path)) continue
            if (Names.isWithin(ent.path, logDir.path)) continue
            val real = try {
                ent.canonicalPath
            } catch (_: Exception) {
                ent.absolutePath
            }
            if (!seenReal.add(real)) continue
            val size = try {
                ent.length()
            } catch (_: Exception) {
                warnings.add("파일을 볼 수 없습니다: ${ent.path}")
                continue
            }
            if (size < minBytes) {
                skippedSmall(1)
                continue
            }
            val mtime = ent.lastModified()
            val locationLabel = if (locationModeBaseDir) {
                Names.buildLocationLabel(ent.path, baseForLocation, sourceLabel)
            } else {
                Names.buildLocationLabelFromRoot(ent.path, baseForLocation)
            }
            val destName = if (options.prefixLocation) Names.applyLocationPrefix(name, locationLabel) else name
            val display = Names.displayPath(ent.path, sourceBase.path)
            files.add(
                MediaFile(
                    sourcePath = ent.absolutePath,
                    sourceUri = null,
                    displayPath = display,
                    origName = name,
                    destName = destName,
                    size = size,
                    mtimeMs = mtime,
                    group = Grouping.makeGroup(options.groupBy, kind, sourceLabel, locationLabel, mtime),
                    kind = kind,
                    location = locationLabel,
                    sourceLabel = sourceLabel
                )
            )
        }
    }

    fun buildGroups(files: List<MediaFile>): List<GroupInfo> {
        val map = LinkedHashMap<String, MutableList<MediaFile>>()
        for (f in files) {
            map.getOrPut(f.group) { ArrayList() }.add(f)
        }
        val out = ArrayList<GroupInfo>()
        for (g in map.keys.sorted()) {
            val rs = map.getValue(g)
            val parts = g.split("/", limit = 2)
            val kind = parts.getOrElse(0) { "" }
            val sub = parts.getOrElse(1) { "" }
            out.add(
                GroupInfo(
                    group = g,
                    kind = kind,
                    sub = sub,
                    count = rs.size,
                    bytes = rs.sumOf { it.size },
                    samples = rs.take(3).map { it.previewName }
                )
            )
        }
        return out
    }

    fun buildFat32List(files: List<MediaFile>): List<Fat32File> {
        return files.filter { Fat32.isRisk(it.size) }
            .sortedByDescending { it.size }
            .take(FAT32_LIST_LIMIT)
            .map { Fat32File(it.origName, it.displayPath, it.size) }
    }

    // ------------- 텅 빈 기존 폴더 정리 (Python 과 같은 규칙) -------------

    private fun protectedFromCleanup(
        d: File,
        cleanupRoot: File,
        baseDir: File,
        destDir: File?,
        logDir: File
    ): Boolean {
        if (destDir != null && (Names.isWithin(d.path, destDir.path) || Names.isWithin(destDir.path, d.path))) return true
        if (Names.isWithin(d.path, logDir.path) || Names.isWithin(logDir.path, d.path)) return true
        if (Names.isSamePath(d.path, cleanupRoot.path) || Names.isWithin(cleanupRoot.path, d.path)) return true
        if (!Names.isWithin(d.path, cleanupRoot.path)) return true
        val rel = Names.relativePath(d.path, cleanupRoot.path) ?: return true
        val parts = rel.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." || it.startsWith(".") }) return true
        if (Names.isRestrictedSubpath(parts)) return true
        val relB = Names.relativePath(d.path, baseDir.path)
        if (relB != null) {
            val bp = relB.split('/').filter { it.isNotEmpty() }
            if (bp.size == 1 && bp[0] in MediaTypes.VIDEO_SOURCES) return true
        }
        return false
    }

    private fun collectPostOrder(
        dir: File,
        cleanupRoot: File,
        baseDir: File,
        destDir: File?,
        logDir: File,
        warnings: MutableList<String>?,
        out: MutableList<File>
    ) {
        val entries = dir.listFiles()
        if (entries == null) {
            if (dir.canRead()) {
                warnings?.add("폴더를 읽을 수 없습니다: ${dir.path}")
            }
            return
        }
        for (ent in entries.sortedBy { it.name }) {
            if (ent.name.startsWith(".")) continue
            if (FileUtil.isSymlink(ent)) continue
            if (!ent.isDirectory) continue
            if (protectedFromCleanup(ent, cleanupRoot, baseDir, destDir, logDir)) continue
            collectPostOrder(ent, cleanupRoot, baseDir, destDir, logDir, warnings, out)
            out.add(ent)
        }
    }

    fun previewEmptySourceDirs(
        cleanupRoots: List<File>,
        baseDir: File,
        destDir: File?,
        logDir: File,
        movedSources: List<String>,
        warnings: MutableList<String>? = null
    ): List<File> {
        val movedReal = HashSet<String>()
        for (s in movedSources) {
            val f = File(s)
            movedReal.add(try { f.canonicalPath } catch (_: Exception) { f.absolutePath })
        }
        val removable = HashSet<String>()
        val result = ArrayList<File>()
        for (root in cleanupRoots) {
            if (!root.isDirectory) continue
            val postOrder = ArrayList<File>()
            collectPostOrder(root, root, baseDir, destDir, logDir, warnings, postOrder)
            for (d in postOrder) {
                val entries = d.listFiles() ?: continue
                var emptyAfter = true
                for (ent in entries) {
                    if (FileUtil.isSymlink(ent)) {
                        emptyAfter = false
                        break
                    }
                    if (ent.isDirectory) {
                        if (ent.absolutePath !in removable) {
                            emptyAfter = false
                            break
                        }
                    } else {
                        val real = try { ent.canonicalPath } catch (_: Exception) { ent.absolutePath }
                        if (real !in movedReal) {
                            emptyAfter = false
                            break
                        }
                    }
                }
                if (emptyAfter) {
                    removable.add(d.absolutePath)
                    result.add(d)
                }
            }
        }
        return result
    }

    fun removeEmptySourceDirs(
        cleanupRoots: List<File>,
        baseDir: File,
        destDir: File?,
        logDir: File,
        warnings: MutableList<String>
    ): List<String> {
        val removed = ArrayList<String>()
        for (root in cleanupRoots) {
            if (!root.isDirectory) continue
            val postOrder = ArrayList<File>()
            collectPostOrder(root, root, baseDir, destDir, logDir, warnings, postOrder)
            for (d in postOrder) {
                val entries = d.listFiles()
                if (entries == null) {
                    warnings.add("폴더를 확인할 수 없어 그대로 뒀어요: ${d.path}")
                    continue
                }
                if (entries.isNotEmpty()) continue
                if (d.delete()) {
                    removed.add(d.absolutePath)
                } else {
                    warnings.add("빈 폴더를 지우지 못했어요: ${d.path}")
                }
            }
        }
        return removed
    }
}
