package com.foldersorter.app.core

import java.util.Calendar
import java.util.Locale

/** 영상·사진 묶는 방법 */
object Grouping {
    const val GROUP_MONTH = "month"
    const val GROUP_MONTH_LOCATION = "month_location"
    const val GROUP_LOCATION = "location"
    const val GROUP_YEAR = "year"
    const val GROUP_SOURCE = "source"

    val GROUP_KEYS: List<String> = listOf(
        GROUP_MONTH_LOCATION, GROUP_LOCATION, GROUP_MONTH, GROUP_YEAR, GROUP_SOURCE
    )
    const val GROUP_DEFAULT = GROUP_MONTH

    val GROUP_LABELS: Map<String, String> = mapOf(
        GROUP_MONTH_LOCATION to "월별 + 위치 (YYYY-MM_위치)",
        GROUP_LOCATION to "위치별 (위치 이름)",
        GROUP_MONTH to "월별 (YYYY-MM)",
        GROUP_YEAR to "연도별 (YYYY)",
        GROUP_SOURCE to "원본 폴더별"
    )

    val GROUP_SHORT: Map<String, String> = mapOf(
        GROUP_MONTH_LOCATION to "월별+위치",
        GROUP_LOCATION to "위치별",
        GROUP_MONTH to "월별",
        GROUP_YEAR to "연도별",
        GROUP_SOURCE to "원본 폴더별"
    )

    /**
     * 결과 폴더 경로(상대): '영상/2026-07' · '영상/2026-07_DJI Album' · '사진/Camera' 처럼
     * 분류(영상·사진) + 묶음 이름.
     */
    fun makeGroup(
        groupBy: String,
        kind: String,
        sourceLabel: String,
        locationLabel: String?,
        mtimeMs: Long
    ): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = mtimeMs
        val ym = String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
        val year = String.format(Locale.US, "%04d", cal.get(Calendar.YEAR))
        val loc = Names.safeGroupName(Names.cleanLocationLabel(locationLabel).ifEmpty { "기타" })
        val sub = when (groupBy) {
            GROUP_MONTH_LOCATION -> "${ym}_$loc"
            GROUP_LOCATION -> loc
            GROUP_YEAR -> year
            GROUP_SOURCE -> Names.safeGroupName(sourceLabel)
            else -> ym
        }
        return "$kind/${Names.safeGroupName(sub)}"
    }

    /** 미리보기용 그룹 예시 문구 */
    fun exampleText(groupBy: String): String {
        return when (groupBy) {
            GROUP_MONTH_LOCATION -> "예: 영상/2026-07_DJI Album · 사진/2026-04_Camera"
            GROUP_LOCATION -> "예: 영상/DJI Album · 사진/Camera"
            GROUP_YEAR -> "예: 영상/2026 · 사진/2025"
            GROUP_SOURCE -> "예: 영상/DCIM · 영상/Movies"
            else -> "예: 영상/2026-07 · 사진/2026-04"
        }
    }
}
