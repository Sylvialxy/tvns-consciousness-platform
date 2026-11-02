package com.example.platform.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.example.platform.cateye.EegDisplayFilter
import kotlin.math.abs

data class EegWindowStats(
    val robustSpanRaw: Int, val baselineShiftRaw: Int,
    val largeJumps: Int, val nearRailSamples: Int
)

/** Five-second monitoring trace. Raw EEG is retained separately by CatEyeSessionRecorder. */
class EegView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val capacity = 256 * 5
    private val samples = DoubleArray(capacity)
    private val rawSamples = ShortArray(capacity)
    private val displayFilter = EegDisplayFilter()
    private var next = 0
    private var count = 0
    private var sinceStats = 0
    var onWindowStats: ((EegWindowStats) -> Unit)? = null
    private val path = Path()
    private val background = Paint().apply { color = Color.WHITE }
    private val grid = Paint().apply { color = Color.rgb(226, 233, 242); strokeWidth = 1f }
    private val trace = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 93, 169)
        strokeWidth = 1.7f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    fun addSamples(values: ShortArray) {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        for (sample in values) {
            rawSamples[next] = sample
            samples[next] = displayFilter.process(sample)
            next = (next + 1) % capacity
            if (count < capacity) count++
            sinceStats++
        }
        if (count == capacity && sinceStats >= 256) {
            sinceStats = 0
            val ordered = ShortArray(capacity) { rawSamples[(next + it) % capacity] }
            val sorted = ordered.sorted()
            val span = sorted[capacity * 95 / 100].toInt() - sorted[capacity * 5 / 100].toInt()
            val firstSecond = ordered.take(256).sorted()[128].toInt()
            val lastSecond = ordered.takeLast(256).sorted()[128].toInt()
            val jumps = ordered.asList().zipWithNext().count { (a, b) -> abs(b.toInt() - a.toInt()) >= 20_000 }
            val edges = ordered.count { abs(it.toInt()) >= 32_000 }
            onWindowStats?.invoke(EegWindowStats(span, abs(lastSecond - firstSecond), jumps, edges))
        }
        invalidate()
    }

    fun clearData() {
        count = 0
        next = 0
        sinceStats = 0
        displayFilter.reset()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, background)
        for (step in 1..4) canvas.drawLine(w * step / 5f, 0f, w * step / 5f, h, grid)
        for (step in 1..7) canvas.drawLine(0f, h * step / 8f, w, h * step / 8f, grid)
        if (count < 2) return

        val start = (next - count + capacity) % capacity
        // A few extremes must not flatten the rest of the trace. The display scale
        // is intentionally automatic and has no physical amplitude calibration.
        val representative = (0 until count step 8).map { samples[(start + it) % capacity] }.sorted()
        val low = representative[representative.size * 5 / 100]
        val high = representative[representative.size * 95 / 100]
        val center = (low + high) / 2.0
        val halfSpan = ((high - low) / 2.0).coerceAtLeast(1.0) * 1.4
        path.reset()
        // Map one averaged value to each pixel column. Connecting all 1280 samples
        // at phone width overdraws vertical jumps into a solid blue rectangle.
        val columns = width.coerceAtLeast(1)
        var first = true
        for (column in 0 until columns) {
            val from = column * capacity / columns
            if (from >= count) break
            val until = ((column + 1) * capacity / columns).coerceAtLeast(from + 1).coerceAtMost(count)
            var sum = 0.0
            for (i in from until until) sum += samples[(start + i) % capacity]
            val mean = sum / (until - from)
            val y = (h * (0.5 - (mean - center) / (2.0 * halfSpan))).toFloat().coerceIn(h * 0.05f, h * 0.95f)
            if (first) { path.moveTo(column.toFloat(), y); first = false }
            else path.lineTo(column.toFloat(), y)
        }
        canvas.drawPath(path, trace)
    }
}
