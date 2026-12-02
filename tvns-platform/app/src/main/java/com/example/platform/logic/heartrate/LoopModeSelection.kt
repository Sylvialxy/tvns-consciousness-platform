package com.example.platform.logic.heartrate

import com.example.platform.sj01.Sj01Mode

object LoopModeSelection {
    fun defaults(modes:List<Sj01Mode>,current:Int?,preferredB:Int?):Pair<Sj01Mode,Sj01Mode> {
        require(modes.isNotEmpty()) { "至少需要一个已保存模式" }
        val a=modes.firstOrNull { it.id==current } ?: modes.minBy { it.id }
        val b=modes.firstOrNull { it.id==preferredB && it.id!=a.id } ?: modes.filter { it.id!=a.id }.minByOrNull { it.id } ?: a
        return a to b
    }
    fun sameWaveform(a:Sj01Mode,b:Sj01Mode):Boolean {
        val metadata=setOf("id","dur","flags")
        return a.type==b.type && a.flags==b.flags &&
            a.parameters.filterKeys { it !in metadata }==b.parameters.filterKeys { it !in metadata }
    }
}
