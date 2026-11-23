package com.example.platform.logic.strategy

/** Preserves the existing enhancement/maintenance rule and its 10/60 sample windows. */
internal class LegacyFeedbackRule {
    private val history=ArrayDeque<Double>()
    fun threshold(value:Double,baseline:Double):Boolean = value>baseline*1.2
    fun trend(value:Double,maintenance:Boolean):Boolean {
        history.addLast(value);while(history.size>60)history.removeFirst()
        if(history.size<60)return maintenance
        val difference=history.takeLast(10).average()-history.average()
        return if(difference>0.5)true else if(difference< -0.5)false else maintenance
    }
}
