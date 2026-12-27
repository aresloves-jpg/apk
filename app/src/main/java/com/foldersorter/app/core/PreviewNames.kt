package com.foldersorter.app.core

/** 같은 실행 안에서 같은 폴더에 이름이 겹치면 미리보기에서도 _1, _2 를 붙여 보여 줌 */
object PreviewNames {
    fun assignPreviewNames(files: List<MediaFile>): List<MediaFile> {
        val used = HashSet<String>()
        val out = ArrayList<MediaFile>(files.size)
        for (rec in files) {
            val (stem, suffix) = Names.splitExt(rec.destName)
            var n = 0
            while (true) {
                val cand = if (n == 0) rec.destName else "${stem}_$n$suffix"
                val key = rec.group + "\u0000" + cand
                if (used.add(key)) {
                    out.add(rec.copy(previewName = cand))
                    break
                }
                n++
            }
        }
        return out
    }
}
