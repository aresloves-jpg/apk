package com.foldersorter.app.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.foldersorter.app.R
import com.foldersorter.app.core.DestinationChoice
import com.foldersorter.app.core.Destinations
import com.foldersorter.app.core.SafPrefs
import com.foldersorter.app.core.SavedTreeRef
import com.foldersorter.app.core.StorageDrive
import com.foldersorter.app.core.StorageDiagnosis
import com.foldersorter.app.core.StorageEvents
import com.foldersorter.app.core.StorageLabels
import com.foldersorter.app.core.StorageMath
import com.foldersorter.app.core.StorageVolumeHelper
import com.foldersorter.app.core.TreeUriInfo
import com.foldersorter.app.core.UsbDiagnostics
import com.foldersorter.app.core.sanitizeFolderName
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.io.File

/**
 * 세 탭(폴더 정리 · 영상·사진 · 선택 복사)이 함께 쓰는 "저장 위치 선택" 카드.
 * - 감지된 저장소(내장 · SD카드 · USB 외장하드)를 남은 용량과 함께 보여 줍니다.
 * - 외장하드를 터치하면 SAF 권한을 한 번에 연결하고 저장 위치로 고릅니다.
 * - 외장하드가 안 보이면 NTFS/exFAT · 전원 · OTG 도움말을 펼쳐 보여 줍니다.
 * - v1.2.0: 빠른 선택 바로 아래에 "만들 폴더 이름 (선택)" 입력칸과
 *   실시간 "저장 위치 미리보기" 한 줄을 보여 줍니다. (탭마다 따로 기억)
 */
class StoragePanel(
    private val fragment: Fragment,
    private val host: LinearLayout,
    private val currentProvider: () -> DestinationChoice?,
    private val presetsProvider: (
        drives: List<StorageDrive>,
        saved: List<SafPrefs.SavedTree>,
        persisted: Set<String>
    ) -> List<QuickPreset>,
    private val onChoose: (DestinationChoice) -> Unit,
    private val onTapInternal: () -> Unit,
    private val onTapExternal: (StorageDrive) -> Unit,
    private val onPickFile: () -> Unit,
    private val onPickSaf: (StorageDrive?) -> Unit,
    private val emptyCurrentText: String = "아직 저장 위치를 고르지 않았어요.",
    private val customNameProvider: () -> String = { "" },
    private val onCustomNameChanged: (String) -> Unit = {},
    private val previewProvider: (String) -> String = { "" }
) {
    data class QuickPreset(val label: String, val selected: Boolean, val onClick: () -> Unit)

    private var helpExpanded = false
    private var lastLevel: String? = null
    private var drives: List<StorageDrive> = emptyList()

    // 입력칸은 한 번만 만들어 재사용합니다(새로 그려도 글자·커서 유지)
    private var customSection: LinearLayout? = null
    private var customEdit: EditText? = null
    private var customPreview: TextView? = null
    private var customWarn: TextView? = null

    fun refresh() {
        val ctx = fragment.context ?: return
        val d = StorageVolumeHelper.scan(ctx)
        val usb = StorageVolumeHelper.usbDevices(ctx)
        val saved = SafPrefs.all(ctx)
        val persisted = SafPrefs.persistedUris(ctx)
        drives = d
        val diag = UsbDiagnostics.diagnose(d, usb)
        if (diag.level != lastLevel) {
            lastLevel = diag.level
            helpExpanded = diag.level != UsbDiagnostics.LEVEL_OK
        }
        render(ctx, diag, saved, persisted)
    }

    // ------------------------------------------------------------------
    //  그리기
    // ------------------------------------------------------------------

    private fun render(
        ctx: Context,
        diag: StorageDiagnosis,
        saved: List<SafPrefs.SavedTree>,
        persisted: Set<String>
    ) {
        val hadFocus = customEdit?.hasFocus() == true
        val selStart = customEdit?.selectionStart ?: 0
        val selEnd = customEdit?.selectionEnd ?: 0

        host.removeAllViews()
        val cur = currentProvider()

        host.addView(titleView(ctx, "💾 저장 위치 (내장 · 외장하드)"))

        // 지금 저장 위치
        val usable = when {
            cur == null -> false
            cur.kind == Destinations.KIND_INPLACE -> false
            cur.kind == Destinations.KIND_SAF -> cur.treeUri != null && cur.treeUri in persisted
            else -> true
        }
        val curBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            setBackgroundResource(if (usable) R.drawable.bg_banner_ok else R.drawable.bg_banner_info)
            layoutParams = lp(ctx, bottom = 8)
        }
        curBox.addView(TextView(ctx).apply {
            text = if (cur == null) emptyCurrentText else "지금 저장 위치: ${cur.label}"
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, if (usable) R.color.ok else R.color.info))
        })
        curBox.addView(TextView(ctx).apply {
            text = currentHint(cur)
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(ctx, R.color.muted))
            setPadding(0, ctx.dp(3), 0, 0)
        })
        host.addView(curBox)

        // 감지된 저장소
        host.addView(sectionLabel(ctx, "감지된 저장소"))
        for (d in drives) host.addView(driveRow(ctx, d, saved, persisted))
        val mountedExternal = drives.count { it.removable && it.mounted }
        if (mountedExternal == 0) {
            host.addView(note(ctx, "외장하드·USB가 아직 감지되지 않았어요. 꽂은 뒤 [외장하드 다시 찾기]를 눌러 주세요."))
        }

        // 진단 배너 — USB 는 꽂혔는데 안 보이거나 아예 못 찾았을 때
        if (diag.level != UsbDiagnostics.LEVEL_OK) {
            val banner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
                setBackgroundResource(R.drawable.bg_banner_warn)
                layoutParams = lp(ctx, bottom = 8)
                isClickable = true
                setOnClickListener {
                    helpExpanded = !helpExpanded
                    refresh()
                }
            }
            banner.addView(TextView(ctx).apply {
                text = "⚠️ ${diag.title}"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.warn))
            })
            banner.addView(TextView(ctx).apply {
                text = diag.message + (if (helpExpanded) "" else " (눌러서 도움말 보기)")
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.warn))
                setPadding(0, ctx.dp(3), 0, 0)
            })
            host.addView(banner)
        }

        // 빠른 선택
        host.addView(sectionLabel(ctx, "빠른 선택"))
        val presets = presetsProvider(drives, saved, persisted)
        if (presets.isNotEmpty()) {
            val group = ChipGroup(ctx).apply {
                setSingleSelection(false)
                layoutParams = lp(ctx, bottom = 4)
            }
            for (p in presets) {
                val chip = Chip(ctx).apply {
                    text = p.label
                    isCheckable = true
                    isChecked = p.selected
                    chipMinHeight = ctx.dp(42).toFloat()
                    textSize = 12.5f
                    setOnClickListener { p.onClick() }
                }
                group.addView(chip)
            }
            host.addView(group)
        }

        // 만들 폴더 이름 (선택) + 실시간 저장 위치 미리보기
        host.addView(customNameSection(ctx))

        // 버튼 1행: 폴더 직접 선택
        val row1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(ctx, top = 4, bottom = 4)
        }
        row1.addView(button(ctx, "📁 폴더 직접 선택 (SAF)", outlined = true, weight = 1f) { onPickSaf(null) })
        row1.addView(button(ctx, "📁 폴더 선택", outlined = true, weight = 1f, startMargin = 6) { onPickFile() })
        host.addView(row1)

        // 버튼 2행: 다시 찾기 + 도움말
        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(ctx, bottom = 4)
        }
        row2.addView(button(ctx, "🔄 외장하드 다시 찾기", outlined = true, weight = 1f) {
            StorageEvents.notifyChanged()
        })
        row2.addView(button(ctx, if (helpExpanded) "💽 도움말 닫기" else "💽 외장하드 인식 도움말", outlined = false, weight = 1f, startMargin = 6) {
            helpExpanded = !helpExpanded
            refresh()
        })
        host.addView(row2)

        if (helpExpanded) host.addView(helpBox(ctx, diag))

        if (hadFocus && customEdit != null) {
            val edit = customEdit!!
            edit.requestFocus()
            val len = edit.text?.length ?: 0
            edit.setSelection(selStart.coerceIn(0, len), selEnd.coerceIn(0, len))
        }
    }

    // ------------------------------------------------------------------
    //  만들 폴더 이름 (선택) + 미리보기
    // ------------------------------------------------------------------

    private fun customNameSection(ctx: Context): View {
        var sec = customSection
        if (sec == null) {
            sec = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = lp(ctx, top = 8, bottom = 4)
            }
            sec.addView(TextView(ctx).apply {
                text = "만들 폴더 이름 (선택)"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
                setPadding(0, 0, 0, ctx.dp(4))
            })
            val edit = EditText(ctx).apply {
                hint = "예: 정리됨, 2026_백업 (비우면 선택한 폴더에 바로 저장)"
                textSize = 14.5f
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                minHeight = ctx.dp(48)
                setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(6))
                setBackgroundResource(R.drawable.bg_row)
                setText(customNameProvider())
                layoutParams = lp(ctx, bottom = 4)
            }
            val preview = TextView(ctx).apply {
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                setTypeface(null, Typeface.BOLD)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val warn = TextView(ctx).apply {
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.warn))
                isSingleLine = true
                visibility = View.GONE
                setPadding(0, ctx.dp(2), 0, 0)
            }
            val noteView = TextView(ctx).apply {
                text = "비우면 고른 저장 위치에 바로 저장해요. 이름을 넣으면 그 이름의 폴더를 새로 만들어 그 안에 정리해요. (없으면 자동으로 만들어요)"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                setLineSpacing(0f, 1.1f)
                setPadding(0, ctx.dp(3), 0, 0)
            }

            fun updatePreview(raw: String) {
                preview.text = previewProvider(raw)
                val clean = sanitizeFolderName(raw)
                if (raw.isNotBlank() && clean != raw.trim()) {
                    warn.visibility = View.VISIBLE
                    warn.text = if (clean.isEmpty()) {
                        "폴더 이름으로 쓸 수 없는 글자뿐이라 하위 폴더를 만들지 않아요 (바로 저장)"
                    } else {
                        "쓸 수 없는 문자( / \\ : * ? \" < > | .. )는 자동으로 바꿔요 → '$clean'"
                    }
                } else {
                    warn.visibility = View.GONE
                }
            }

            edit.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val raw = s?.toString() ?: ""
                    updatePreview(raw)
                    onCustomNameChanged(raw)
                }
            })
            edit.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val raw = edit.text?.toString() ?: ""
                    val clean = sanitizeFolderName(raw)
                    if (clean != raw) {
                        edit.setText(clean)
                        edit.setSelection(clean.length)
                    }
                }
            }

            sec.addView(edit)
            sec.addView(preview)
            sec.addView(warn)
            sec.addView(noteView)

            customSection = sec
            customEdit = edit
            customPreview = preview
            customWarn = warn
            updatePreview(edit.text?.toString() ?: "")
        } else {
            // 새로 그릴 때 미리보기만 최신 저장 위치로 다시 계산
            customPreview?.text = previewProvider(customEdit?.text?.toString() ?: customNameProvider())
            val raw = customEdit?.text?.toString() ?: ""
            val clean = sanitizeFolderName(raw)
            if (customWarn != null) {
                if (raw.isNotBlank() && clean != raw.trim()) {
                    customWarn?.visibility = View.VISIBLE
                    customWarn?.text = if (clean.isEmpty()) {
                        "폴더 이름으로 쓸 수 없는 글자뿐이라 하위 폴더를 만들지 않아요 (바로 저장)"
                    } else {
                        "쓸 수 없는 문자( / \\ : * ? \" < > | .. )는 자동으로 바꿔요 → '$clean'"
                    }
                } else {
                    customWarn?.visibility = View.GONE
                }
            }
        }
        return sec
    }

    private fun currentHint(cur: DestinationChoice?): String {
        if (cur == null) return "아래 감지된 저장소를 터치하거나 빠른 선택을 눌러 주세요."
        if (cur.kind == Destinations.KIND_INPLACE) {
            return "원래 있던 폴더 안에 종류별 폴더(문서·사진 등)로 정리해요."
        }
        if (cur.kind == Destinations.KIND_FILE) {
            val path = cur.path ?: return ""
            val f = File(path)
            val cap = StorageLabels.capacityText(StorageMath.freeBytes(f), StorageMath.totalBytes(f))
            return "$cap · 바로 사용 가능 (폴더가 없으면 만들게요)"
        }
        val uri = cur.treeUri ?: return ""
        val ctx = fragment.context ?: return ""
        val persisted = SafPrefs.hasPersisted(ctx, uri)
        val volId = TreeUriInfo.volumeIdOf(uri)
        val drive = drives.firstOrNull { volId != null && it.volumeId.equals(volId, true) }
        if (!persisted) return "⚠️ 권한이 끊겼어요. 목록에서 외장하드를 다시 터치해 연결해 주세요."
        val cap = if (drive != null) {
            StorageLabels.capacityText(drive.freeBytes, drive.totalBytes)
        } else {
            "남은 공간은 외장하드에서 확인"
        }
        return "$cap · 바로 사용 가능 · 복사+검증으로 저장해요"
    }

    private fun driveRow(
        ctx: Context,
        d: StorageDrive,
        saved: List<SafPrefs.SavedTree>,
        persisted: Set<String>
    ): View {
        val hasSaf = d.isPrimary || saved.any { it.uri in persisted && it.volumeId != null && it.volumeId.equals(d.volumeId, true) }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
            setBackgroundResource(if (d.mounted) R.drawable.bg_row else R.drawable.bg_banner_warn)
            layoutParams = lp(ctx, bottom = 6)
            minimumHeight = ctx.dp(52)
            isClickable = true
            setOnClickListener {
                if (d.isPrimary) onTapInternal() else onTapExternal(d)
            }
        }
        row.addView(TextView(ctx).apply {
            text = StorageLabels.driveTitle(d)
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
        })
        row.addView(TextView(ctx).apply {
            text = StorageLabels.driveSubLine(d, hasSaf)
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(ctx, if (d.mounted) R.color.muted else R.color.warn))
            setPadding(0, ctx.dp(2), 0, 0)
        })
        return row
    }

    private fun helpBox(ctx: Context, diag: StorageDiagnosis): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
            setBackgroundResource(R.drawable.bg_banner_info)
            layoutParams = lp(ctx, top = 4)
        }
        box.addView(TextView(ctx).apply {
            text = "💽 외장하드 인식 도움말"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.info))
        })
        box.addView(TextView(ctx).apply {
            text = "USB 확인: ${diag.usbSummary}"
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
            setPadding(0, ctx.dp(4), 0, ctx.dp(4))
        })
        val checks = diag.checks.ifEmpty { UsbDiagnostics.DEFAULT_CHECKS }
        checks.forEachIndexed { i, c ->
            box.addView(TextView(ctx).apply {
                text = "${i + 1}. $c"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
                setLineSpacing(0f, 1.15f)
                setPadding(0, ctx.dp(3), 0, 0)
            })
        }
        if (diag.level == UsbDiagnostics.LEVEL_OK) {
            box.addView(TextView(ctx).apply {
                text = "지금 외장하드 ${diag.mountedExternalCount}개가 연결돼 있어요. [외장하드 다시 찾기]로 언제든 새로 확인할 수 있어요."
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.info))
                setPadding(0, ctx.dp(4), 0, 0)
            })
        }
        return box
    }

    // ------------------------------------------------------------------
    //  작은 뷰 도우미
    // ------------------------------------------------------------------

    private fun lp(ctx: Context, top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dp(top)
            bottomMargin = ctx.dp(bottom)
        }

    private fun titleView(ctx: Context, t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 17f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
        setPadding(0, 0, 0, ctx.dp(8))
    }

    private fun sectionLabel(ctx: Context, t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
        setPadding(0, ctx.dp(6), 0, ctx.dp(4))
    }

    private fun note(ctx: Context, t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 12.5f
        setTextColor(ContextCompat.getColor(ctx, R.color.muted))
        setLineSpacing(0f, 1.15f)
        setPadding(0, ctx.dp(2), 0, ctx.dp(6))
    }

    private fun button(
        ctx: Context,
        label: String,
        outlined: Boolean,
        weight: Float,
        startMargin: Int = 0,
        onClick: () -> Unit
    ): MaterialButton {
        val btn = if (outlined) {
            MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        } else {
            MaterialButton(ctx)
        }
        return btn.apply {
            text = label
            textSize = 12.5f
            minHeight = ctx.dp(48)
            isAllCaps = false
            setPadding(ctx.dp(4), 0, ctx.dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                marginStart = ctx.dp(startMargin)
            }
            setOnClickListener { onClick() }
        }
    }

    companion object {
        /** 권한을 허용해 둔 외장하드마다 [외장하드 루트] · [외장하드 › 정리됨] 빠른 선택 칩을 만듭니다. */
        fun addExternalPresets(
            out: MutableList<QuickPreset>,
            cur: DestinationChoice?,
            drives: List<StorageDrive>,
            saved: List<SafPrefs.SavedTree>,
            persisted: Set<String>,
            onChoose: (DestinationChoice) -> Unit
        ) {
            val refs = saved.map { SavedTreeRef(it.uri, it.volumeId) }
            for ((label, choice) in Destinations.externalPresets(drives, refs, persisted)) {
                out.add(QuickPreset(label, Destinations.same(cur, choice)) { onChoose(choice) })
            }
        }
    }
}
