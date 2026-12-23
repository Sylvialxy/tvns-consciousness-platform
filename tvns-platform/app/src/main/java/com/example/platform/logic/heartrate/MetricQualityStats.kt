package com.example.platform.logic.heartrate

/** Counts episodes, not UI refreshes; durations use monotonic sample time. */
internal class MetricQualityStats {
    data class Total(val episodes:Int,val durationMs:Long)
    private data class State(val at:Long,val reason:String?)
    private val states=mutableMapOf<FeedbackMetric,State>()
    private val totals=mutableMapOf<FeedbackMetric,MutableMap<String,Total>>()
    private fun category(issue:String?):String? = issue?.let {
        when {
            it.contains("包不连续") -> "采集包不连续"
            it.contains("工频已回落") || it.contains("工频恢复") -> "工频回落后复核"
            it.contains("工频") -> "工频干扰"
            it.contains("原始采样") || it.contains("非有限") || it.contains("扰动") -> "原始信号异常"
            it.contains("RR") -> "心搏或RR质量不足"
            it.contains("心搏") -> "等待新心搏"
            it.contains("心率") -> "心率估计待确认"
            it.contains("窗口") || it.contains("等待") -> "窗口或指标准备"
            else -> it
        }
    }
    @Synchronized fun reset() { states.clear();totals.clear() }
    private fun update(metric:FeedbackMetric,reason:String,count:Int=0,ms:Long=0) {
        val map=totals.getOrPut(metric){mutableMapOf()};val old=map[reason] ?: Total(0,0)
        map[reason]=Total(old.episodes+count,old.durationMs+ms.coerceAtLeast(0))
    }
    @Synchronized fun observe(metric:FeedbackMetric,at:Long,issue:String?) {
        val old=states[metric]
        if(old!=null && at<=old.at)return
        val reason=category(issue)
        if(old!=null) {
            val elapsed=at-old.at
            old.reason?.let { update(metric,it,ms=elapsed.coerceAtMost(1500)) }
            if(elapsed>1500)update(metric,"采集更新中断",count=1,ms=elapsed-1500)
        }
        if(reason!=null && (old?.reason!=reason || at-(old?.at ?: at)>1500))update(metric,reason,count=1)
        states[metric]=State(at,reason)
    }
    @Synchronized fun snapshot(metric:FeedbackMetric,now:Long):Map<String,Total> {
        val result=totals[metric]?.toMutableMap() ?: mutableMapOf()
        fun add(reason:String,count:Int,ms:Long) {
            val old=result[reason] ?: Total(0,0);result[reason]=Total(old.episodes+count,old.durationMs+ms)
        }
        states[metric]?.let { state ->
            val elapsed=(now-state.at).coerceAtLeast(0)
            state.reason?.let { add(it,0,elapsed.coerceAtMost(1500)) }
            if(elapsed>1500)add("采集更新中断",1,elapsed-1500)
        }
        return result
    }
    fun summary(metric:FeedbackMetric,now:Long):String = snapshot(metric,now).entries
        .sortedByDescending { it.value.durationMs }.joinToString("\n") { (reason,total) ->
            "$reason：${total.episodes}次，累计${total.durationMs/1000}秒"
        }.ifEmpty { "暂无无效记录" }
}
