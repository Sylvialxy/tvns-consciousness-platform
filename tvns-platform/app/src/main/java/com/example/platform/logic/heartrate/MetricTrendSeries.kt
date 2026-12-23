package com.example.platform.logic.heartrate

/** Display samples only. Missing results remain gaps, independent of the wall-clock viewport. */
internal class MetricTrendSeries(private val windowMs: Long = 60_000, private val capacity: Int = 512) {
    data class Point(val at: Long, val hr: Double?)
    data class Gap(val start:Long,val end:Long,val from:Point?,val to:Point?,val short:Boolean)
    data class Window(val start: Long, val end: Long, val points: List<Point>, val lastValidAt: Long?) {
        val ageMs: Long? get() = lastValidAt?.let { (end-it).coerceAtLeast(0) }
        fun segments(maxGapMs: Long): List<List<Point>> {
            val result=mutableListOf<List<Point>>()
            var run=mutableListOf<Point>()
            fun flush() { if(run.isNotEmpty())result+=run;run=mutableListOf() }
            for(point in points) {
                if(point.hr==null) { flush();continue }
                if(run.lastOrNull()?.let { point.at-it.at>maxGapMs }==true)flush()
                run+=point
            }
            flush();return result
        }
        fun gaps(maxGapMs:Long,expectedSpacingMs:Long,shortGapMs:Long=3000):List<Gap> {
            val runs=segments(maxGapMs)
            if(runs.isEmpty()) {
                val beginning=points.firstOrNull()?.at ?: if(lastValidAt!=null)start else return emptyList()
                return listOf(Gap(beginning,end,null,null,false))
            }
            val gaps=mutableListOf<Gap>()
            val first=runs.first().first()
            points.firstOrNull()?.takeIf { it.hr==null && it.at<first.at }?.let { gaps+=Gap(it.at,first.at,null,first,false) }
            runs.zipWithNext { a,b ->
                val from=a.last();val to=b.first()
                val beginning=(from.at+expectedSpacingMs).coerceAtMost(to.at)
                gaps+=Gap(beginning,to.at,from,to,to.at-beginning<=shortGapMs)
            }
            val last=runs.last().last()
            if(points.lastOrNull()?.hr==null || end-last.at>maxGapMs)
                gaps+=Gap((last.at+expectedSpacingMs).coerceAtMost(end),end,last,null,false)
            return gaps
        }
    }
    private val points=ArrayDeque<Point>()
    private var lastInputAt=-1L
    private var lastValidAt: Long?=null
    init { require(windowMs>0 && capacity>0) }
    fun reset() { points.clear();lastInputAt=-1;lastValidAt=null }
    fun add(at:Long,value:Double?):Boolean {
        if(at<=lastInputAt)return false
        lastInputAt=at
        val measured=value?.takeIf { it.isFinite() }
        if(measured!=null)lastValidAt=at
        points.addLast(Point(at,measured));prune(at)
        return true
    }
    private fun prune(now:Long) {
        while(points.isNotEmpty() && (points.first().at<now-windowMs || points.size>capacity))points.removeFirst()
    }
    fun window(now:Long):Window {
        prune(now)
        return Window(now-windowMs,now,points.filter { it.at<=now },lastValidAt)
    }
}
