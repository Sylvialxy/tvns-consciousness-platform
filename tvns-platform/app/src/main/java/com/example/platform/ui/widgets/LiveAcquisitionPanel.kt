package com.example.platform.ui.widgets

import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.ecg.EcgDataRepository
import com.example.platform.wristband.WristbandOutputSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import com.example.platform.logic.heartrate.FeedbackMetric

/** Display only: these metrics never feed the stimulation controller. */
class LiveAcquisitionPanel(fragment: Fragment) : LinearLayout(fragment.requireContext()) {
    init {
        orientation = VERTICAL
        val settings = WristbandOutputSettings(context)
        val rate = Button(context)
        fun refreshRate() { rate.text = "输出采样率：${settings.rateHz} Hz ▾" }
        refreshRate()
        rate.setOnClickListener {
            val rates = intArrayOf(250, 125, 500, 1000)
            android.app.AlertDialog.Builder(context).setTitle("采集输出 / 导出采样率")
                .setSingleChoiceItems(rates.map { if(it==250) "原始采样率（250 Hz，不重采样）" else "$it Hz" }.toTypedArray(), rates.indexOf(settings.rateHz)) { dialog, index ->
                    settings.rateHz = rates[index]; refreshRate(); dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        addView(rate)
        addView(TextView(context).apply { text = "腕表原始 250 Hz；输出按设置重采样，插值不增加原始信号细节"; textSize = 11f })
        val history=com.example.platform.logic.heartrate.MetricDisplayCache()
        val metrics = TextView(context).apply { textSize = 12f }
        addView(metrics)
        fragment.viewLifecycleOwnerLiveData.observe(fragment, object : androidx.lifecycle.Observer<androidx.lifecycle.LifecycleOwner> {
            override fun onChanged(owner: androidx.lifecycle.LifecycleOwner) {
            fragment.viewLifecycleOwnerLiveData.removeObserver(this)
            owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refreshRate()
                    val repo = EcgDataRepository.instance
                    val sample = repo.triggerFlow.value
                    val now=android.os.SystemClock.elapsedRealtime()
                    metrics.text=FeedbackMetric.values().joinToString("\n") { metric ->
                        val display=history.present(metric,sample,now,repo.liveDataGeneration)
                        val preview=sample?.takeIf { !display.current && now-it.receivedAtMs in 0..1500 }
                            ?.let { repo.filteredPreview.value(metric,it.receivedAtMs) }
                        val value=(preview ?: display.value)?.let { String.format(Locale.US,"%.1f",it) } ?: "--"
                        val age=if(preview!=null) "（滤波参考）" else if(display.value!=null && !display.current) "（历史，${display.ageSeconds}秒前）" else ""
                        "${metric.label}：$value ${metric.unit}$age（约${metric.warmupSeconds}秒后，每${metric.intervalSeconds}秒更新）"
                    }
                    delay(1000)
                }
            }
        }
            }
        })
    }
}
