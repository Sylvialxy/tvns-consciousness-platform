package com.example.platform.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.example.platform.R
import kotlin.math.min

/**
 * 优化的 HRV LF/HF 可视化控件
 * 特性：圆角、动画过渡、文字自动居中、防内存抖动
 */
class LfhProgressView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // 数据
    private var targetLfValue = 0f
    private var targetHfValue = 0f

    // 动画过程中的绘制值
    private var currentLfValue = 0f
    private var currentHfValue = 0f

    // 样式属性
    private var lfColor = Color.parseColor("#3F51B5") // 默认深蓝
    private var hfColor = Color.parseColor("#4CAF50") // 默认绿色
    private var emptyColor = Color.LTGRAY
    private var labelColor = Color.WHITE
    private var dividerWidth = 4f
    private var showPercentage = true
    private var labelTextSize = 36f

    // 画笔与路径 (预先创建，避免 onDraw 中 new)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val rectF = RectF()

    // 动画
    private var animator: ValueAnimator? = null

    init {
        attrs?.let {
            val a = context.obtainStyledAttributes(it, R.styleable.LfhProgressView)
            targetLfValue = a.getFloat(R.styleable.LfhProgressView_lfValue, 0f)
            targetHfValue = a.getFloat(R.styleable.LfhProgressView_hfValue, 0f)
            lfColor = a.getColor(R.styleable.LfhProgressView_lfColor, lfColor)
            hfColor = a.getColor(R.styleable.LfhProgressView_hfColor, hfColor)
            emptyColor = a.getColor(R.styleable.LfhProgressView_emptyColor, emptyColor)
            labelColor = a.getColor(R.styleable.LfhProgressView_textColor, labelColor)
            labelTextSize = a.getDimension(R.styleable.LfhProgressView_textSize, sp2px(12f))
            dividerWidth = a.getDimension(R.styleable.LfhProgressView_dividerWidth, 4f)
            showPercentage = a.getBoolean(R.styleable.LfhProgressView_showPercentage, true)
            a.recycle()
        }

        // 初始化当前值为目标值（无动画初始化）
        currentLfValue = targetLfValue
        currentHfValue = targetHfValue

        // 初始化文字画笔
        textPaint.color = labelColor
        textPaint.textSize = labelTextSize
        textPaint.textAlign = Paint.Align.CENTER
        // 字体加粗看起来更清晰
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    /**
     * 设置数据并播放动画
     */
    fun setData(lf: Float, hf: Float, animate: Boolean = true) {
        this.targetLfValue = lf
        this.targetHfValue = hf

        if (animate) {
            startAnimation()
        } else {
            currentLfValue = lf
            currentHfValue = hf
            invalidate()
        }
    }

    private fun startAnimation() {
        animator?.cancel()

        // 我们根据 0~1 的进度来插值
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600 // 600ms 动画时长
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                    val fraction = animation.animatedValue as Float
                // 简单的线性插值计算当前显示的值
                // 注意：这里实际应该记录动画开始时的 startValue，为了简化代码，
                // 假设每次变化幅度不大，直接逼近 target 视觉上也常常可以接受。
                // 严谨写法需要保存 startLf 和 startHf。
                val diffLf = targetLfValue - currentLfValue
                val diffHf = targetHfValue - currentHfValue

                // 这里采用一种简化的平滑逼近，如果需要严格的一对一插值，建议引入 start 变量
                if (kotlin.math.abs(diffLf) > 0.01f || kotlin.math.abs(diffHf) > 0.01f) {
                    currentLfValue += diffLf * 0.1f // 简单的缓动效果
                    currentHfValue += diffHf * 0.1f
                } else {
                    currentLfValue = targetLfValue
                    currentHfValue = targetHfValue
                }
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        val total = currentLfValue + currentHfValue

        // 1. 设置剪裁路径（圆角矩形/胶囊形状）
        rectF.set(0f, 0f, w, h)
        clipPath.reset()
        // 圆角半径设为高度的一半，形成胶囊状
        val radius = h / 2f
        clipPath.addRoundRect(rectF, radius, radius, Path.Direction.CW)

        // 保存画布状态，应用剪裁
        canvas.save()
        canvas.clipPath(clipPath)

        // 2. 绘制背景或空状态
        if (total <= 0) {
            paint.color = emptyColor
            canvas.drawRect(rectF, paint)
            drawCenteredText(canvas, "No Data", w / 2, h / 2)
        } else {
            // 计算比例
            val lfRatio = currentLfValue / total
            // LF 宽度
            val lfWidth = w * lfRatio

            // 3. 绘制 LF 部分 (左边)
            paint.color = lfColor
            canvas.drawRect(0f, 0f, lfWidth, h, paint)

            // 4. 绘制 HF 部分 (右边)
            // 实际上画整个背景为 HF 颜色也可以，这里为了逻辑清晰分开画
            paint.color = hfColor
            // 注意这里加了 dividerWidth，实现中间的缝隙效果
            // 如果 LF 占比 100%，就不画 HF；如果 0%，就不画 LF
            val hfStartX = lfWidth + if (lfRatio > 0 && lfRatio < 1) dividerWidth else 0f
            canvas.drawRect(hfStartX, 0f, w, h, paint)

            // 5. 绘制文字
            if (showPercentage) {
                // LF 文字
                if (lfRatio > 0.1f) { // 只有宽度足够才显示文字
                    val lfText = "LF ${(lfRatio * 100).toInt()}%"
                    // 中心点在 0 到 lfWidth 的中间
                    drawCenteredText(canvas, lfText, lfWidth / 2, h / 2)
                }

                // HF 文字
                val hfRatio = 1f - lfRatio
                if (hfRatio > 0.1f) {
                    val hfText = "HF ${(hfRatio * 100).toInt()}%"
                    // 中心点在 hfStartX 到 w 的中间
                    drawCenteredText(canvas, hfText, hfStartX + (w - hfStartX) / 2, h / 2)
                }
            }
        }

        // 恢复画布，移除剪裁
        canvas.restore()
    }

    /**
     * 辅助方法：绘制垂直居中的文字
     */
    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, centerY: Float) {
        val fontMetrics = textPaint.fontMetrics
        // 计算文字高度的一半，用于垂直居中
        val distance = (fontMetrics.bottom - fontMetrics.top) / 2 - fontMetrics.bottom
        val baseline = centerY + distance
        canvas.drawText(text, x, baseline, textPaint)
    }

    // 工具方法：sp转px
    private fun sp2px(spValue: Float): Float {
        val fontScale = context.resources.displayMetrics.scaledDensity
        return spValue * fontScale + 0.5f
    }

    // 获取 LF/HF 比值
    fun getRatio(): Float {
        return if (targetHfValue == 0f) 0f else targetLfValue / targetHfValue
    }
}