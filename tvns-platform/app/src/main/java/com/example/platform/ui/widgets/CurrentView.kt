package com.example.platform.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.widget.TextView
import com.example.platform.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

class CurrentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    // UI 组件
    private val tvTitle: TextView
    private val tvRangeHint: TextView
    private val tvValue: TextView
    private val btnDecrease: MaterialButton
    private val btnIncrease: MaterialButton
    private val slider: Slider

    // 逻辑参数
    private var minValue = 0.0f
    private var maxValue = 3.6f // 通常 tVNS 最大到 2.0-3.6mA
    private var stepSize = 0.1f

    // 状态标记
    private var isInternalChange = false // 用于防止 setIntensity 触发回调

    /**
     * 强度变化回调
     * 参数 Float: 当前电流值 (mA)
     * 只有用户操作（点击按钮或拖动滑块）时才会触发
     */
    var onIntensityChangeListener: ((Float) -> Unit)? = null

    init {
        // 1. 加载布局
        LayoutInflater.from(context).inflate(R.layout.layout_current_view, this, true)

        // 2. 绑定视图
        tvTitle = findViewById(R.id.tv_title)
        tvRangeHint = findViewById(R.id.tv_range_hint)
        tvValue = findViewById(R.id.tv_value)
        btnDecrease = findViewById(R.id.btn_decrease)
        btnIncrease = findViewById(R.id.btn_increase)
        slider = findViewById(R.id.slider)

        // 3. 读取自定义属性
        attrs?.let {
            val typedArray = context.obtainStyledAttributes(it, R.styleable.StimulationControlView)
            minValue = typedArray.getFloat(R.styleable.StimulationControlView_scv_minValue, 0.0f)
            maxValue = typedArray.getFloat(R.styleable.StimulationControlView_scv_maxValue, 3.0f)
            stepSize = typedArray.getFloat(R.styleable.StimulationControlView_scv_stepSize, 0.1f)
            val defaultVal = typedArray.getFloat(R.styleable.StimulationControlView_scv_defaultValue, 0.0f)
            val title = typedArray.getString(R.styleable.StimulationControlView_scv_title)

            if (!title.isNullOrEmpty()) {
                tvTitle.text = title
            }
            typedArray.recycle()

            // 初始化 Slider
            configureSlider(defaultVal)
        }

        // 如果没有属性也初始化一次
        if (slider.valueTo != maxValue) {
            configureSlider(0f)
        }

        minValue = 0f
        maxValue = 25f
        stepSize = 1f
        tvTitle.text = "刺激档位（设备回读）"
        configureSlider(0f)
        updateRangeHint()
        setupListeners()
    }

    private fun configureSlider(defaultValue: Float) {
        slider.valueFrom = minValue
        slider.valueTo = maxValue
        slider.stepSize = stepSize
        // 确保默认值在范围内
        val safeVal = defaultValue.coerceIn(minValue, maxValue)
        slider.value = safeVal
        updateValueDisplay(safeVal)
    }

    private fun setupListeners() {
        // --- Slider 监听 ---
        slider.addOnChangeListener { _, value, fromUser ->
            // 实时更新数值显示
            updateValueDisplay(value)

            // 如果是用户拖动，我们选择在拖动过程中不发指令(防抖)，或者每隔一定时间发
            // 这里为了安全，我们把发送逻辑放在 onStopTrackingTouch 或 按钮点击中
            // 但如果需要在拖动时实时发送，可以直接在这里调用：
            // if (fromUser) onIntensityChangeListener?.invoke(value)
        }

        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                // 开始拖动，可以在这里暂停其他 UI 更新
            }

            override fun onStopTrackingTouch(slider: Slider) {
                // 停止拖动时，发送最终值
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                notifyValueChange(slider.value)
            }
        })

        // --- 按钮监听 ---
        btnDecrease.setOnClickListener {
            changeValueByStep(-1)
        }

        btnIncrease.setOnClickListener {
            changeValueByStep(1)
        }
    }

    /**
     * 通过按钮步进调整数值
     * direction: 1 为增加, -1 为减少
     */
    private fun changeValueByStep(direction: Int) {
        val current = BigDecimal(slider.value.toDouble())
        val step = BigDecimal(stepSize.toDouble())

        val nextValBD = if (direction > 0) current.add(step) else current.subtract(step)

        // 修正精度并转回 Float
        val nextVal = nextValBD.setScale(1, RoundingMode.HALF_UP).toFloat()

        if (nextVal in minValue..maxValue) {
            // 标记为内部变化，防止 Slider 的 Listener 误判（虽然我们主要靠 notifyValueChange）
            isInternalChange = true
            slider.value = nextVal
            isInternalChange = false

            // 按钮点击因为是离散操作，立即发送指令
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            notifyValueChange(nextVal)
        }
    }

    /**
     * 统一触发回调
     */
    private fun notifyValueChange(value: Float) {
        onIntensityChangeListener?.invoke(value)
    }

    private fun updateValueDisplay(value: Float) {
        tvValue.text = "${value.toInt()} 档"
    }

    private fun updateRangeHint() {
        tvRangeHint.text = "0～25 档，21～25 档需确认固件能力"
    }

    // --- 公开 API ---

    /**
     * 外部回显当前值（静默更新，不触发回调）
     * 用于：从设备读取到当前电流，同步更新 UI
     */
    fun setIntensity(value: Float) {
        val safeValue = value.coerceIn(minValue, maxValue)
        // 如果差异很小，不更新，防止 UI 抖动
        if (abs(slider.value - safeValue) < 0.01f) return

        isInternalChange = true
        slider.value = safeValue
        isInternalChange = false
        // 只更新显示，不触发 notifyValueChange
        updateValueDisplay(safeValue)
    }

    /**
     * 获取当前值
     */
    fun getIntensity(): Float {
        return slider.value
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        slider.isEnabled = enabled
        btnDecrease.isEnabled = enabled
        btnIncrease.isEnabled = enabled
        this.alpha = if (enabled) 1.0f else 0.6f
    }
}
