package com.example.platform.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.example.platform.ecg.BiquadNotchFilter
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.exp

/**
 * ECG 实时监测波形显示控件（开发与科研观察用途）
 *
 * 显示链路:
 *   原始mV → 0.5Hz高通 → 50Hz陷波 → 40Hz低通 → 自适应Y轴 → 绘制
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
    private val windowSeconds = 10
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

    // --- Y 轴 ---
    private var yMax = 1.0f
    private var yMin = -0.5f
    private var adaptiveYMax = 1.0
    private var adaptiveYMin = -0.5

    // =========================================================================
    // 0.5-40Hz 监测显示滤波器
    // =========================================================================
    //
    // [1] 0.5Hz 一阶 IIR 高通 —— 去除呼吸基线漂移
    //     差分方程: y[n] = α_hp · (y[n-1] + x[n] - x[n-1])
    //     α_hp = 1 / (1 + 2π·fc/fs),  fc=0.5, fs=200  →  α ≈ 0.9843
    //
    // [2] 40Hz 一阶 IIR 低通 —— 去除高频噪声 + 抑制高通振铃
    //     差分方程: y[n] = α_lp · x[n] + (1 - α_lp) · y[n-1]
    //     α_lp = 1 - exp(-2π·fc/fs),  fc=40, fs=200  →  α ≈ 0.7165
    //
    // 初始化策略: 第一个样本 x[0] 时，令 y_hp[0]=0, y_lp[0]=0,
    //             从第二个样本起正常运行，避免 DC 瞬态。
    // =========================================================================

    private val hpAlpha: Double get() = 1.0 / (1.0 + 2.0 * PI * 0.5 / sampleRate)
    private val lpAlpha: Double get() = 1.0 - exp(-2.0 * PI * 40.0 / sampleRate)

    // 滤波器状态 (null = 未初始化)
    private var hpPrevIn: Double? = null    // x[n-1]
    private var hpPrevOut: Double? = null   // y_hp[n-1]
    private var lpPrevOut: Double? = null   // y_lp[n-1]
    private var displayNotch = BiquadNotchFilter(sampleRateHz = sampleRate)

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

                // --- 0.5Hz 高通滤波 ---
                val hpOut: Double
                if (hpPrevIn == null) {
                    // 第一个样本: 记录 DC 参考, 输出 0
                    hpPrevIn = rawValue
                    hpPrevOut = 0.0
                    hpOut = 0.0
                } else {
                    hpOut = hpAlpha * (hpPrevOut!! + rawValue - hpPrevIn!!)
                    hpPrevIn = rawValue
                    hpPrevOut = hpOut
                }

                // --- 50Hz 陷波：抑制电源、接地和共模耦合造成的工频干扰 ---
                val notchOut = displayNotch.process(hpOut)

                // --- 40Hz 低通滤波 ---
                val lpOut: Double
                if (lpPrevOut == null) {
                    lpOut = notchOut
                } else {
                    lpOut = lpAlpha * notchOut + (1.0 - lpAlpha) * lpPrevOut!!
                }
                lpPrevOut = lpOut

                displayQueue.add(lpOut)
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
        rawDataQueue.addAll(values)
        while (rawDataQueue.size > sampleRate * 2) {
            rawDataQueue.poll()
        }
    }

    /** 配置当前数据源采样率，用于显示速度、窗口长度和滤波系数。 */
    fun setSampleRate(hz: Int) {
        require(hz > 0) { "采样率必须大于 0" }
        if (sampleRate == hz) return
        sampleRate = hz
        displayNotch = BiquadNotchFilter(sampleRateHz = sampleRate)
        rawDataQueue.clear()
        displayQueue.clear()
        fractionalPoints = 0.0
        resetFilters()
        invalidate()
    }

    /** Clear the previous signal when the monitoring source is changed. */
    fun clearData() {
        rawDataQueue.clear()
        displayQueue.clear()
        fractionalPoints = 0.0
        resetFilters()
        adaptiveYMax = 1.0
        adaptiveYMin = -0.5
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
        hpPrevIn = null
        hpPrevOut = null
        lpPrevOut = null
        displayNotch.reset()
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

        val dataSpan = (dataMax - dataMin).coerceAtLeast(0.01)
        val margin = dataSpan * 0.3
        val targetMax = dataMax + margin
        val targetMin = dataMin - margin

        // 扩大快(α=0.15)、缩小慢(α=0.02)，避免Y轴抖动
        val adaptUp = 0.15
        val adaptDown = 0.02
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
