package com.example.platform.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.example.platform.ecg.EcgDisplayFilter
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * ECG 实时监测波形显示控件（开发与科研观察用途）
 *
 * 显示链路:
 *   原始mV → 四阶0.5Hz高通 → 两节50Hz陷波 → 四阶45Hz低通 → 自适应Y轴
 *
 * 特性:
 *   - 双缓冲数据池：蓝牙批量包 → 恒速取样，消除帧间跳跃
 *   - 自适应Y轴：根据信号极值平滑缩放，适配不同设备/导联幅度
 *   - 白底黑线和心电网格显示风格；纵轴为自适应缩放，不用于诊断幅值测量
 */
class EcgView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // --- 配置参数 ---
    private var sampleRate = 200
    private val windowSeconds = 5
    private val maxPointCount: Int get() = sampleRate * windowSeconds

    // --- 双缓冲数据池 ---
    private val rawDataQueue = ConcurrentLinkedQueue<Double>()
    private val displayQueue = ConcurrentLinkedQueue<Double>()

    // --- 绘图组件 ---
    private val mPath = Path()
    private val wavePaint = Paint().apply {
        color = Color.parseColor("#1A1A1A")
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
        isAntiAlias = true
        strokeJoin = Paint.Join.MITER
        strokeCap = Paint.Cap.BUTT
    }
    private val gridPaint = Paint().apply { color = Color.parseColor("#E8E8E8"); strokeWidth = 1f }
    private val boldGridPaint = Paint().apply { color = Color.parseColor("#C0C0C0"); strokeWidth = 1.5f }
    private val bgPaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textSize = 11f * resources.displayMetrics.scaledDensity
    }

    // --- Y 轴 ---
    private var yMax = 1.0f
    private var yMin = -0.5f
    private var adaptiveYMax = 1.0
    private var adaptiveYMin = -0.5

    // Display-only cascade; independent from physiological analysis.
    private var displayFilter = EcgDisplayFilter(sampleRate)

    // --- 帧同步 ---
    private var lastFrameTime = 0L
    private var fractionalPoints = 0.0

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (lastFrameTime == 0L) {
                lastFrameTime = frameTimeNanos
                Choreographer.getInstance().postFrameCallback(this)
                return
            }

            val dtSec = (frameTimeNanos - lastFrameTime) / 1_000_000_000.0
            lastFrameTime = frameTimeNanos

            fractionalPoints += dtSec * sampleRate
            val pointsToTake = fractionalPoints.toInt()
            fractionalPoints -= pointsToTake

            var needInvalidate = false

            for (i in 0 until pointsToTake) {
                val rawValue = rawDataQueue.poll() ?: break

                displayQueue.add(rawValue)
                needInvalidate = true

                while (displayQueue.size > maxPointCount) {
                    displayQueue.poll()
                }
            }

            if (needInvalidate) {
                invalidate()
            }

            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun addDataList(values: List<Double>) {
        // Filter every sample before limiting the rendering backlog.
        rawDataQueue.addAll(values.map { displayFilter.process(it) })
        while (rawDataQueue.size > sampleRate * 2) {
            rawDataQueue.poll()
        }
    }

    /** 配置当前数据源采样率，用于显示速度、窗口长度和滤波系数。 */
    fun setSampleRate(hz: Int) {
        require(hz > 0) { "采样率必须大于 0" }
        if (sampleRate == hz) return
        sampleRate = hz
        displayFilter = EcgDisplayFilter(sampleRate)
        rawDataQueue.clear()
        displayQueue.clear()
        fractionalPoints = 0.0
        resetFilters()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameTime = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        rawDataQueue.clear()
        displayQueue.clear()
        resetFilters()
        adaptiveYMax = 1.0
        adaptiveYMin = -0.5
        yMax = 1.0f
        yMin = -0.5f
    }

    private fun resetFilters() {
        displayFilter.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width.toFloat()
        val height = height.toFloat()

        canvas.drawRect(0f, 0f, width, height, bgPaint)
        drawGrid(canvas, width, height)

        if (displayQueue.isEmpty()) return

        mPath.reset()
        val points = displayQueue.toList()
        if (points.isEmpty()) return

        // --- 自适应 Y 轴 ---
        var dataMax = Double.NEGATIVE_INFINITY
        var dataMin = Double.POSITIVE_INFINITY
        for (p in points) {
            if (p > dataMax) dataMax = p
            if (p < dataMin) dataMin = p
        }

        // Do not magnify disconnected-input micro-noise into a full-height trace.
        val dataSpan = (dataMax - dataMin).coerceAtLeast(1.0)
        val center = (dataMax + dataMin) / 2.0
        val margin = dataSpan * 0.3
        val targetMax = center + dataSpan / 2.0 + margin
        val targetMin = center - dataSpan / 2.0 - margin

        // 扩大快(α=0.15)、缩小慢(α=0.02)，避免Y轴抖动
        val adaptUp = 0.15
        // Once the burst has scrolled away, do not keep flattening the recovered ECG.
        val adaptDown = if (adaptiveYMax-adaptiveYMin > 5*dataSpan) 0.25 else 0.02
        if (targetMax > adaptiveYMax) {
            adaptiveYMax += (targetMax - adaptiveYMax) * adaptUp
        } else {
            adaptiveYMax += (targetMax - adaptiveYMax) * adaptDown
        }
        if (targetMin < adaptiveYMin) {
            adaptiveYMin += (targetMin - adaptiveYMin) * adaptUp
        } else {
            adaptiveYMin += (targetMin - adaptiveYMin) * adaptDown
        }

        yMax = adaptiveYMax.toFloat()
        yMin = adaptiveYMin.toFloat()

        val xStep = width / (maxPointCount - 1).toFloat()
        val yScale = height / (yMax - yMin)

        val screenPoints = FloatArray(points.size * 2)
        for (i in points.indices) {
            val x = i * xStep
            val rawY = height - (points[i] - yMin) * yScale
            val y = rawY.coerceIn(0.0, height.toDouble()).toFloat()
            screenPoints[i * 2] = x
            screenPoints[i * 2 + 1] = y
        }

        mPath.moveTo(screenPoints[0], screenPoints[1])
        for (i in 1 until points.size) {
            mPath.lineTo(screenPoints[i * 2], screenPoints[i * 2 + 1])
        }
        canvas.drawPath(mPath, wavePaint)
        canvas.drawText("显示 0.5–45Hz · ${windowSeconds}秒 · 纵轴范围 %.2f mV".format(yMax - yMin),
            8f * resources.displayMetrics.density, height - 8f * resources.displayMetrics.density, scalePaint)
    }

    private fun drawGrid(canvas: Canvas, w: Float, h: Float) {
        val gridCountX = 250
        val gridWidth = w / gridCountX
        for (i in 0..gridCountX) {
            val x = i * gridWidth
            val paint = if (i % 5 == 0) boldGridPaint else gridPaint
            canvas.drawLine(x, 0f, x, h, paint)
        }
        val gridHeight = gridWidth
        val gridCountY = (h / gridHeight).toInt()
        for (i in 0..gridCountY) {
            val y = h - (i * gridHeight)
            val paint = if (i % 5 == 0) boldGridPaint else gridPaint
            canvas.drawLine(0f, y, w, y, paint)
        }
    }

    fun setRange(min: Float, max: Float) {
        this.yMin = min
        this.yMax = max
        adaptiveYMin = min.toDouble()
        adaptiveYMax = max.toDouble()
    }
}
