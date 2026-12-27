package com.foldersorter.app.core

/** "만들 폴더 이름" 정리 규칙과 저장 위치 미리보기 문구 (순수 Kotlin, 안드로이드 의존 없음) */
const val PREVIEW_PREFIX = "저장 위치 미리보기: "
const val PREVIEW_MODE_SORT = "sort"
const val PREVIEW_MODE_MEDIA = "media"
const val PREVIEW_MODE_SELECTIVE = "selective"

/** 폴더 이름으로 쓸 수 없는 최대 길이 */
const val FOLDER_NAME_MAX_LEN = 60

private val ILLEGAL_FOLDER_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
private val WHITESPACE_RUN = Regex("""\s+""")
private val UNDERSCORE_RUN = Regex("""_{2,}""")
private val DOT_RUN = Regex("""\.{2,}""")

/**
 * 사용자가 입력한 "만들 폴더 이름"을 실제 폴더 이름으로 안전하게 다듬습니다.
 * - 비었거나 공백뿐이면 "" (하위 폴더를 만들지 않고 바로 저장)
 * - `/ \ : * ? " < > |`, 제어문자 → `_`
 * - 연속 공백 → 공백 1개, 연속 `_` → `_` 1개, `..`(점 2개 이상) → `.` 1개
 * - 앞뒤 공백 · 점 · `_` 제거, "." / ".." 는 빈 이름으로 처리
 * - 최대 [FOLDER_NAME_MAX_LEN] 자
 */
fun sanitizeFolderName(raw: String?): String {
    if (raw == null) return ""
    if (raw.isBlank()) return ""
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when {
            ch.isWhitespace() -> sb.append(' ')
            ch.code < 0x20 || ch in ILLEGAL_FOLDER_CHARS -> sb.append('_')
            else -> sb.append(ch)
        }
    }
    var s = sb.toString()
    s = WHITESPACE_RUN.replace(s, " ")
    s = UNDERSCORE_RUN.replace(s, "_")
    s = DOT_RUN.replace(s, ".")
    s = s.trim().trim('.', ' ', '_')
    if (s.isEmpty() || s == "." || s == "..") return ""
    if (s.length > FOLDER_NAME_MAX_LEN) {
        s = s.take(FOLDER_NAME_MAX_LEN).trim().trim('.', ' ', '_')
    }
    return s
}

/** 칩(caption)용으로 너무 긴 폴더 라벨을 뒤쪽(폴더 이름)이 보이게 줄입니다. */
fun shortenLabel(label: String, maxLen: Int = 40): String {
    val t = label.trim()
    if (t.length <= maxLen) return t
    return "…" + t.takeLast(maxLen - 1)
}

/**
 * 저장 위치 미리보기 한 줄 문구.
 *  - sort:      `저장 위치 미리보기: USB 드라이브 › 2026_정리 › 문서 · 사진 · 영상`
 *  - media:     `저장 위치 미리보기: USB 드라이브 › 2026_정리 › 영상 / 2026-12`
 *  - selective: `저장 위치 미리보기: USB 드라이브 › 2026_정리`
 */
fun destinationPreviewText(
    baseLabel: String?,
    customName: String?,
    mode: String,
    sortExample: String = "문서 · 사진 · 영상",
    mediaExample: String = "영상 / 2026-12"
): String {
    val base = baseLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "저장 위치"
    val custom = sanitizeFolderName(customName)
    val parts = ArrayList<String>(4)
    parts.add(base)
    if (custom.isNotEmpty()) parts.add(custom)
    when (mode) {
        PREVIEW_MODE_SORT -> if (sortExample.isNotBlank()) parts.add(sortExample)
        PREVIEW_MODE_MEDIA -> if (mediaExample.isNotBlank()) parts.add(mediaExample)
    }
    return PREVIEW_PREFIX + parts.joinToString(" › ")
}

/** 영상·사진 탭 묶기 방식별 미리보기 예시 (예: `영상 / 2026-12`) */
fun mediaGroupExample(groupBy: String): String = when (groupBy) {
    Grouping.GROUP_MONTH_LOCATION -> "영상 / 2026-12_위치"
    Grouping.GROUP_LOCATION -> "영상 / 위치"
    Grouping.GROUP_YEAR -> "영상 / 2026"
    Grouping.GROUP_SOURCE -> "영상 / DCIM"
    else -> "영상 / 2026-12"
}
