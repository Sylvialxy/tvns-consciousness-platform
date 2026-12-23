package com.example.platform.ui.widgets

import com.example.platform.logic.heartrate.MetricTrendSeries
import com.example.platform.logic.heartrate.MetricTrendSeries.Point
import android.content.Context
import android.graphics.*
import android.view.View
import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Continuous display-only interpolation between observed rates; never feeds control or recording. */
class HeartRateTrendView(context: Context) : View(context) {
    enum class Stage { CONFIRMING, STIMULATING }
    private data class Band(val start: Long, var end: Long?, val stage: Stage)
    private val bands = ArrayDeque<Band>()
    private val series = MetricTrendSeries()
    private var displayAnchor:Point?=null
    var intervalSeconds = 1
    var hasCurrentValue = false
    var unavailableReason = "等待有效指标"
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var preparing = false
    var preparationLabel = ""
    var threshold: Double? = null
    var metricLabel = "心率"
    var falling = false
    var status = "等待心率数据"
    var statusColor = Color.parseColor("#2563EB")
    private var axisLow = 60.0
    private var axisHigh = 110.0
    private val density = resources.displayMetrics.density
    fun reset() { lastReference=null;displayAnchor=null;series.reset(); bands.clear(); threshold = null; hasCurrentValue=false; axisLow = 60.0; axisHigh = 110.0; invalidate() }
    /** Actual control phases only; interpolated display points never create a band. */
    fun setStage(at: Long, stage: Stage?) {
        val open = bands.lastOrNull()?.takeIf { it.end == null }
        if (open?.stage == stage) return
        open?.end = at.coerceAtLeast(open.start)
        if (stage != null) bands.addLast(Band(at, null, stage))
        while (bands.size > 256) bands.removeFirst()
        invalidate()
    }
    private var lastReference: Long? = null
    fun add(at: Long, hr: Double?, reference: Boolean = false) {
        if(series.add(at,hr)) {
            if(reference) lastReference=at
            if(hr!=null && hr.isFinite())displayAnchor=Point(at,hr)
            invalidate()
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fun color(hex: String) { paint.color = Color.parseColor(hex); paint.pathEffect = null; paint.style = Paint.Style.FILL }
        val left = 34f * density; val right = width - 12f * density
        val top = 32f * density; val bottom = height - 24f * density
        if (bottom <= top || right <= left) return
        if(preparing) {
            paint.textSize=13f*density; paint.typeface=Typeface.DEFAULT_BOLD
            val text=preparationLabel
            val tw=paint.measureText(text); val cx=(left+right)/2; val cy=(top+bottom)/2
            color("#EFF6FF");canvas.drawRoundRect(cx-tw/2-12*density,cy-18*density,cx+tw/2+12*density,cy+12*density,16*density,16*density,paint)
            color("#0F766E");canvas.drawText(text,cx-tw/2,cy,paint);paint.typeface=Typeface.DEFAULT
            return
        }
        // The viewport follows time even when valid physiological results are unavailable.
        val end=SystemClock.elapsedRealtime()
        val window=series.window(end)
        val start=window.start
        val visible=window.points
        val maxGapMs=intervalSeconds.coerceAtLeast(1)*1500L+500
        val waiting=!hasCurrentValue || window.ageMs?.let { it>maxGapMs }!=false
        val values = visible.mapNotNull { it.hr } + listOfNotNull(threshold)
        if (metricLabel != "心率" && values.isNotEmpty()) {
            val low = values.minOrNull()!!; val high = values.maxOrNull()!!
            val margin = maxOf((high-low)*0.15, high*0.05, 0.1)
            axisLow = (low-margin).coerceAtLeast(0.0); axisHigh = high+margin
        }
        // Expand on a fixed tick grid; an arriving point cannot resize both
        // axes every second and make an unchanged rate appear to move.
        values.minOrNull()?.let { if (metricLabel == "心率" && it < axisLow + 3) axisLow = maxOf(0.0, floor((it - 5) / 10) * 10) }
        values.maxOrNull()?.let { if (metricLabel == "心率" && it > axisHigh - 3) axisHigh = ceil((it + 5) / 10) * 10 }
        val step = if(metricLabel != "心率") maxOf((axisHigh-axisLow)/5, 0.01) else if (axisHigh - axisLow <= 60) 10.0 else 20.0
        val lo = floor(axisLow / step) * step
        val hi = ceil(axisHigh / step) * step
        fun x(at: Long) = left + ((at - start).toDouble() / (end - start).coerceAtLeast(1) * (right - left)).toFloat()
        fun y(hr: Double) = bottom - ((hr - lo) / (hi - lo) * (bottom - top)).toFloat()
        paint.textSize = 11f * density
        paint.color = statusColor; paint.style = Paint.Style.FILL; paint.pathEffect = null
        paint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(status.take(24), (right-paint.measureText(status.take(24))).coerceAtLeast(left), 17f * density, paint)
        paint.typeface = Typeface.DEFAULT
        threshold?.let { target ->
            color("#FFF7F7"); canvas.drawRect(left, if(falling) y(target).coerceIn(top,bottom) else top, right, if(falling) bottom else y(target).coerceIn(top,bottom), paint)
        }
        val visibleBands = bands.filter { it.start < end && (it.end ?: end) > start }
        // Draw time intervals behind the grid and curve, clipped to the same
        // time axis. Purple starts only after the device confirms B is running.
        visibleBands.forEach { band ->
            color(if (band.stage == Stage.CONFIRMING) "#FFF0D6" else "#EDE5FF")
            canvas.drawRect(x(maxOf(start, band.start)), top,
                x(minOf(end, band.end ?: end)), bottom, paint)
        }
        val gaps=window.gaps(maxGapMs,intervalSeconds.coerceAtLeast(1)*1000L)
        for (i in 0..((hi - lo) / step).toInt()) {
            val value = lo + step * i
            color("#E2E8F0"); paint.strokeWidth = density; canvas.drawLine(left, y(value), right, y(value), paint)
            color("#64748B"); canvas.drawText(String.format(Locale.US, if(step < 1) "%.2f" else "%.0f", value), 0f, y(value) + 4 * density, paint)
        }
        fun reference(value: Double?, hex: String, label: String) {
            if (value == null) return
            color(hex); paint.strokeWidth = 1.5f * density
            canvas.drawLine(left, y(value), right, y(value), paint)
            paint.pathEffect = null
            canvas.drawText("$label ${String.format(Locale.US, "%.1f", value)}", left + 4 * density,
                y(value) - 5 * density, paint)
        }
        reference(threshold, "#DC2626", "触发阈值")
        val run = mutableListOf<Point>()
        fun drawRun() {
            if (run.size < 2) {
                run.firstOrNull()?.let { color("#2563EB"); canvas.drawCircle(x(it.at), y(it.hr!!), 2f * density, paint) }
                run.clear(); return
            }
            val xs = run.map { x(it.at) }
            val ys = run.map { y(it.hr!!) }
            val slopes = (0 until run.lastIndex).map { i -> (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]) }
            val tangent = ys.indices.map { i ->
                when {
                    i == 0 -> slopes.first()
                    i == ys.lastIndex -> slopes.last()
                    slopes[i - 1] * slopes[i] <= 0f -> 0f
                    else -> 2f / (1f / slopes[i - 1] + 1f / slopes[i])
                }
            }
            val path = Path().apply { moveTo(xs.first(), ys.first()) }
            for (i in 0 until run.lastIndex) {
                val dx = (xs[i + 1] - xs[i]) / 3f
                val low = minOf(ys[i], ys[i + 1]); val high = maxOf(ys[i], ys[i + 1])
                // Bound the controls by their observed endpoints: smoothing
                // cannot invent an extra peak or threshold crossing.
                path.cubicTo(xs[i] + dx, (ys[i] + tangent[i] * dx).coerceIn(low, high),
                    xs[i + 1] - dx, (ys[i + 1] - tangent[i + 1] * dx).coerceIn(low, high), xs[i + 1], ys[i + 1])
            }
            color("#2563EB"); paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f * density; paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, paint)
            run.clear()
        }
        // Display-only interpolation and last-value hold; never stored in the sample series.
        val displayPoints=visible.filter { it.hr!=null }.toMutableList()
        if(displayPoints.isEmpty())displayAnchor?.let { displayPoints+=Point(start,it.hr) }
        displayPoints.lastOrNull()?.let { if(it.at<end)displayPoints+=Point(end,it.hr) }
        run.addAll(displayPoints);drawRun()
        val lastMeasured=displayPoints.lastOrNull()
        lastMeasured?.let { point ->
            color("#FFFFFF");canvas.drawCircle(x(point.at),y(point.hr!!),4*density,paint)
            color("#2563EB");canvas.drawCircle(x(point.at),y(point.hr!!),2.5f*density,paint)
        }
        if(lastMeasured==null) {
            color("#64748B");paint.textSize=12f*density
            val message=if(waiting)unavailableReason else "等待有效${metricLabel}"
            canvas.drawText(message.take(26),((left+right-paint.measureText(message.take(26)))/2).coerceAtLeast(left),(top+bottom)/2,paint)
        }
        color("#64748B"); paint.textSize = 9.5f * density
        val ageSeconds=window.ageMs?.div(1000)
        val footer=if(lastReference?.let { it >= start } == true) "近60秒 · 含滤波参考值（不参与触发）" + if(waiting || gaps.isNotEmpty()) " · 含补线" else ""
            else if(waiting && ageSeconds!=null) "近60秒 · 显示补线，上次有效值${ageSeconds}秒前"
            else if(gaps.isNotEmpty()) "近60秒 · 含显示补线" else "最近 60 秒"
        canvas.drawText(footer,left,height-5*density,paint)
        if(visibleBands.isNotEmpty()) {
            val legend="橙：越阈确认  紫：B 运行"
            if(paint.measureText(footer)+paint.measureText(legend)+12*density<right-left)
                canvas.drawText(legend,right-paint.measureText(legend),height-5*density,paint)
        }
    }
}
