package com.example.platform.logic.strategy

data class RmssdTrendProgress(val samples: Int = 0, val differenceMs: Double? = null) {
    val ready: Boolean get() = samples >= 60
}

/** Preserves the existing enhancement/maintenance rule and its 10/60 sample windows. */
internal class LegacyFeedbackRule {
    private val history=ArrayDeque<Double>()
    val progress: RmssdTrendProgress get() = RmssdTrendProgress(
        history.size,
        if(history.size>=60) history.takeLast(10).average()-history.average() else null
    )
    fun threshold(value:Double,baseline:Double):Boolean = value>baseline*1.2
    fun trend(value:Double,maintenance:Boolean):Boolean {
        history.addLast(value);while(history.size>60)history.removeFirst()
        if(history.size<60)return maintenance
        val difference=progress.differenceMs!!
        return if(difference>0.5)true else if(difference< -0.5)false else maintenance
    }
}
