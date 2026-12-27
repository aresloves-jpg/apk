package com.foldersorter.app.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.foldersorter.app.R
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.JobState
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Context.toast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

/** 기록 탭에서 동적으로 카드(제목·내용·버튼)를 만듭니다. */
object HistoryCardFactory {
    fun makeCard(context: Context, title: String, body: String, actionLabel: String? = null, onAction: (() -> Unit)? = null): LinearLayout {
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(R.drawable.bg_card)
        val pad = context.dp(14)
        card.setPadding(pad, pad, pad, pad)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = context.dp(10)
        card.layoutParams = lp

        val titleView = TextView(context)
        titleView.text = title
        titleView.textSize = 14.5f
        titleView.setTextColor(ContextCompat.getColor(context, R.color.on_surface))
        titleView.setTypeface(null, android.graphics.Typeface.BOLD)
        card.addView(titleView)

        val bodyView = TextView(context)
        bodyView.text = body
        bodyView.textSize = 13f
        bodyView.setTextColor(ContextCompat.getColor(context, R.color.muted))
        bodyView.setLineSpacing(0f, 1.15f)
        bodyView.setPadding(0, context.dp(4), 0, 0)
        card.addView(bodyView)

        if (actionLabel != null && onAction != null) {
            val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            btn.text = actionLabel
            btn.textSize = 13.5f
            btn.minHeight = context.dp(48)
            val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            blp.topMargin = context.dp(8)
            btn.layoutParams = blp
            btn.setOnClickListener { onAction() }
            card.addView(btn)
        }
        return card
    }

    fun makeInfoBanner(context: Context, text: String, warn: Boolean = false): TextView {
        val v = TextView(context)
        v.text = text
        v.textSize = 13f
        v.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
        v.setBackgroundResource(if (warn) R.drawable.bg_banner_warn else R.drawable.bg_banner_info)
        v.setTextColor(ContextCompat.getColor(context, if (warn) R.color.warn else R.color.info))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = context.dp(10)
        v.layoutParams = lp
        return v
    }
}

/** 진행 상황 패널을 JobCenter 상태와 연결합니다. */
class JobPanelBinder(
    private val fragment: Fragment,
    root: View,
    private val kinds: Set<String>,
    private val onFinished: (JobState) -> Unit
) {
    private val context: Context = fragment.requireContext()
    private val panel: View = root.findViewById(R.id.jobPanel)
    private val stepView: TextView = root.findViewById(R.id.jobStep)
    private val progressBar: android.widget.ProgressBar = root.findViewById(R.id.jobProgress)
    private val percentView: TextView = root.findViewById(R.id.jobPercent)
    private val fileView: TextView = root.findViewById(R.id.jobFile)
    private val countsView: TextView = root.findViewById(R.id.jobCounts)
    private val messageView: TextView = root.findViewById(R.id.jobMessage)
    private val cancelButton: Button = root.findViewById(R.id.btnCancelJob)
    private var lastHandledFinishedAt: Long? = null

    fun start() {
        cancelButton.setOnClickListener { JobCenter.cancel() }
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            fragment.viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobCenter.state.collect { st -> render(st) }
            }
        }
    }

    private fun countsLine(st: JobState): String {
        val parts = ArrayList<String>()
        if (st.verified > 0) parts.add("복사+검증 ${st.verified}개")
        if (st.moved > 0) parts.add("이동 ${st.moved}개")
        if (st.duplicateSkipped > 0) parts.add("이미 있어 건너뜀 ${st.duplicateSkipped}개")
        if (st.failed > 0) parts.add("실패 ${st.failed}개")
        if (st.skippedNoSpace > 0) parts.add("공간 부족 ${st.skippedNoSpace}개")
        if (st.originalDeleted > 0) parts.add("원본 삭제 ${st.originalDeleted}개")
        if (st.removedDirs > 0) parts.add("빈 폴더 정리 ${st.removedDirs}개")
        if (st.cancelled > 0) parts.add("중단 ${st.cancelled}개")
        return parts.joinToString(" · ")
    }

    private fun render(st: JobState?) {
        if (st == null || st.kind !in kinds) {
            panel.visibility = View.GONE
            return
        }
        panel.visibility = View.VISIBLE
        stepView.text = st.step
        progressBar.progress = st.percent
        val totalText = if (st.totalBytes > 0) {
            " · ${Formatting.formatSize(st.doneBytes)} / ${Formatting.formatSize(st.totalBytes)}"
        } else ""
        percentView.text = "${st.percent}% · ${st.doneFiles}/${st.totalCount}개$totalText"
        fileView.text = st.currentFile
        countsView.text = countsLine(st)
        countsView.visibility = if (countsView.text.isNullOrBlank()) View.GONE else View.VISIBLE
        val running = st.isRunning
        cancelButton.visibility = if (running) View.VISIBLE else View.GONE
        cancelButton.isEnabled = running && !st.cancelRequested
        cancelButton.text = if (st.cancelRequested) "중단 요청됨…" else "중단"
        val msg = buildString {
            if (st.message.isNotBlank()) append(st.message)
            if (!st.error.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("⚠️ ").append(st.error)
            }
        }
        messageView.text = msg
        if (!running && st.finishedAt != null && st.finishedAt != lastHandledFinishedAt) {
            lastHandledFinishedAt = st.finishedAt
            onFinished(st)
        }
    }
}
