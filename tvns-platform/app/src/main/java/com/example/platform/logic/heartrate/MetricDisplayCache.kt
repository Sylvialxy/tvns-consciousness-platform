package com.example.platform.logic.heartrate

/** View-only history is never exposed as a control sample. A new collection discards it. */
internal class MetricDisplayCache {
    data class Display(val value:Double?,val current:Boolean,val ageSeconds:Long?,val reason:String)
    private data class Reading(val at:Long,val value:Double)
    private val readings=mutableMapOf<FeedbackMetric,Reading>()
    private var generation=Long.MIN_VALUE
    fun present(metric:FeedbackMetric,sample:TriggerEcgSample?,now:Long,collection:Long):Display {
        if(collection!=generation) { readings.clear();generation=collection }
        val at=sample?.let { metric.updatedAt(it) }
        val value=sample?.let { metric.value(it) }
        val reason=when {
            sample==null || now-sample.receivedAtMs !in 0..2000 -> "采集更新中断"
            metric.displayIssue(sample)!=null -> metric.displayIssue(sample)!!
            value==null -> "等待有效${metric.label}"
            at==null || at<=0 || now-at !in 0..(metric.intervalSeconds*2000L+1500) -> "结果已过期"
            else -> ""
        }
        if(reason.isEmpty() && value!=null && at!=null) {
            readings[metric]=Reading(at,value)
            return Display(value,true,(now-at).coerceAtLeast(0)/1000,"")
        }
        val previous=readings[metric]
        return Display(previous?.value,false,previous?.let { (now-it.at).coerceAtLeast(0)/1000 },reason)
    }
}
