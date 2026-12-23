package com.example.platform.logic.heartrate

import android.content.Context

object MetricTimingSettings {
    fun validate(metric: FeedbackMetric, window: Int, interval: Int) {
        require(window in if(metric==FeedbackMetric.HEART_RATE) 5..30 else 30..300) { "Invalid window: $window" }
        require(interval in if(metric==FeedbackMetric.HEART_RATE) 1..5 else 5..30) { "Invalid update interval: $interval" }
    }
    fun load(context: Context) {
        val prefs=context.getSharedPreferences("metric_timing",Context.MODE_PRIVATE)
        FeedbackMetric.values().forEach { metric ->
            val window=prefs.getInt("${metric.name}_window",if(metric==FeedbackMetric.HEART_RATE) 5 else 60)
            val interval=prefs.getInt("${metric.name}_interval",if(metric==FeedbackMetric.HEART_RATE) 1 else 5)
            if(runCatching { validate(metric,window,interval) }.isSuccess) {
                metric.warmupSeconds=window;metric.intervalSeconds=interval
            }
        }
    }
    fun save(context: Context, values: List<Pair<Int,Int>>) {
        val metrics=FeedbackMetric.values()
        require(values.size==metrics.size)
        metrics.forEachIndexed { i,m -> validate(m,values[i].first,values[i].second) }
        val editor=context.getSharedPreferences("metric_timing",Context.MODE_PRIVATE).edit()
        metrics.forEachIndexed { i,m ->
            m.warmupSeconds=values[i].first;m.intervalSeconds=values[i].second
            editor.putInt("${m.name}_window",m.warmupSeconds).putInt("${m.name}_interval",m.intervalSeconds)
        }
        editor.apply()
    }
}
