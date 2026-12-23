package com.example.platform.ui.widgets

import android.graphics.Color
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.*
import com.example.platform.ecg.EcgDataRepository
import com.example.platform.logic.heartrate.FeedbackMetric
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/** Four live values stay visible regardless of the selected control strategy. */
class LiveMetricsView(fragment: Fragment) : LinearLayout(fragment.requireContext()) {
    private val history=com.example.platform.logic.heartrate.MetricDisplayCache()
    init {
        orientation=VERTICAL
        val density=resources.displayMetrics.density
        fun dp(n:Int)=(n*density).toInt()
        val cells=FeedbackMetric.values().map { metric ->
            TextView(context).apply {
                textSize=12f;setTextColor(Color.parseColor("#475569"));setPadding(dp(8),dp(7),dp(8),dp(7))
                maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                setOnClickListener {
                    android.app.AlertDialog.Builder(context).setTitle(metric.label)
                        .setMessage("计算窗口：${metric.warmupSeconds}秒；更新周期：${metric.intervalSeconds}秒。\n${contentDescription}\n\n本次质量统计：\n${EcgDataRepository.instance.metricQualitySummary(metric,android.os.SystemClock.elapsedRealtime())}\n灰色为历史值，仅供显示。")
                        .setPositiveButton("知道了",null).show().getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(Color.parseColor("#1D4ED8"))
                }
                background=android.graphics.drawable.GradientDrawable().apply { setColor(Color.parseColor("#EFF6FF"));cornerRadius=dp(8).toFloat() }
            }
        }
        cells.chunked(2).forEach { pair ->
            addView(LinearLayout(context).apply {
                pair.forEach { cell -> addView(cell,LayoutParams(0,-2,1f).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) }) }
            },LayoutParams(-1,-2))
        }
        fragment.viewLifecycleOwnerLiveData.observe(fragment,object:Observer<LifecycleOwner> {
            override fun onChanged(owner:LifecycleOwner) {
                fragment.viewLifecycleOwnerLiveData.removeObserver(this)
                owner.lifecycleScope.launch {
                    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while(true) {
                            val repo=EcgDataRepository.instance
                            val sample=repo.triggerFlow.value
                            val now=android.os.SystemClock.elapsedRealtime()
                            FeedbackMetric.values().forEachIndexed { i,metric ->
                                val display=history.present(metric,sample,now,repo.liveDataGeneration)
                                val preview=sample?.takeIf { !display.current && now-it.receivedAtMs in 0..1500 }
                                    ?.let { repo.filteredPreview.value(metric,it.receivedAtMs) }
                                val value=preview ?: display.value
                                val shown=value?.let { String.format(Locale.US,"%.1f",it) } ?: "--"
                                val state=if(value!=null) "" else if(repo.liveWindowSeconds<metric.warmupSeconds)
                                    " \u51c6\u5907${repo.liveWindowSeconds}/${metric.warmupSeconds}s" else " \u7b49\u5f85\u6709\u6548\u6570\u636e"
                                val age=if(preview!=null) "（滤波参考）" else if(value!=null && !display.current) " (${display.ageSeconds}秒前)" else ""
                                val text="${metric.label}  $shown ${metric.unit}$age  ⓘ"
                                cells[i].maxLines=if(age.isEmpty())1 else 2
                                cells[i].contentDescription="${metric.label} $shown ${metric.unit}$age$state\n${display.reason}" +
                                    if(preview!=null) "\n滤波参考值仅供观察，不参与基线或触发。" else ""
                                if(cells[i].text.toString()!=text) {
                                    cells[i].text=android.text.SpannableString(text).apply {
                                        val start=metric.label.length+2
                                        setSpan(android.text.style.AbsoluteSizeSpan(18,true),start,start+shown.length,0)
                                        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),start,start+shown.length,0)
                                        setSpan(android.text.style.ForegroundColorSpan(Color.parseColor(if(preview!=null)"#92400E" else if(display.current)"#132B3B" else "#94A3B8")),0,if(display.current)start+shown.length else text.length,0)
                                    }
                                }
                            }
                            val pending = sample?.sourceQualityIssue != null &&
                                now-sample.receivedAtMs in 0..1000 && repo.filteredPreview.pending(sample.receivedAtMs)
                            withTimeoutOrNull(if (pending) 100L else 1000L) { repo.triggerFlow.first { it !== sample } }
                        }
                    }
                }
            }
        })
    }
}
