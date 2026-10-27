package com.example.platform.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.platform.R
import com.example.platform.tvns.StimMode
import com.example.platform.tvns.StimParam
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText

class StimParamView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // 控件引用
    private val tvTitle: TextView
    private val etFreq: TextInputEditText
    private val etWidth: TextInputEditText
    private val toggleMode: MaterialButtonToggleGroup
    private val layoutBurstOptions: LinearLayout
    private val etBurstFreq: TextInputEditText
    private val etBurstCycles: TextInputEditText
    private val etOnTime: TextInputEditText // 对应 BlockOnTime
    private val etOffTime: TextInputEditText // 对应 BlockOffTime

    init {
        // 1. 加载布局
        LayoutInflater.from(context).inflate(R.layout.item_param_block, this, true)

        // 2. 绑定控件
        tvTitle = findViewById(R.id.tv_block_title)
        etFreq = findViewById(R.id.et_freq)
        etWidth = findViewById(R.id.et_width)
        toggleMode = findViewById(R.id.toggle_mode)
        layoutBurstOptions = findViewById(R.id.layout_burst_options)
        etBurstFreq = findViewById(R.id.et_burst_freq)
        etBurstCycles = findViewById(R.id.et_burst_cycles)
        etOnTime = findViewById(R.id.et_on_time)
        etOffTime = findViewById(R.id.et_off_time)

        // 3. 初始化交互逻辑
        setupInteractions()

        // 4. 处理 XML 自定义属性
        attrs?.let {
            val typedArray = context.obtainStyledAttributes(it, R.styleable.StimulationParamView)
            val title = typedArray.getString(R.styleable.StimulationParamView_blockTitle)
            if (!title.isNullOrEmpty()) {
                setTitle(title)
            }
            typedArray.recycle()
        }
    }

    private fun setupInteractions() {
        // 监听模式切换，控制 Burst 选项的显隐
        toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                // 当选中状态发生变化且为选中时
                when (checkedId) {
                    R.id.btn_mode_burst -> layoutBurstOptions.isVisible = true
                    R.id.btn_mode_tonic -> layoutBurstOptions.isVisible = false
                }
            }
        }
    }

    // --- 公开 API ---

    /**
     * 设置卡片标题
     */
    fun setTitle(title: String) {
        tvTitle.text = title
    }

    /**
     * 获取当前用户输入的参数并封装为 StimParam 对象
     *
     * @return 如果校验通过返回数据对象，如果校验失败(必填项为空)返回 null
     * 注意：这里只封装了 UI 上有的参数，电流(Intensity)和总时长(Duration)使用默认值
     */
    fun getParams(): StimParam? {
        val freqStr = etFreq.text.toString()
        val widthStr = etWidth.text.toString()
        val blockOnStr = etOnTime.text.toString()
        val blockOffStr = etOffTime.text.toString()

        // 1. 基础非空校验
        if (freqStr.isEmpty() || widthStr.isEmpty() || blockOnStr.isEmpty() || blockOffStr.isEmpty()) {
            return null
        }

        // 2. 解析基础数值
        val freq = freqStr.toIntOrNull() ?: return null
        val width = widthStr.toIntOrNull() ?: return null
        val blockOn = blockOnStr.toIntOrNull() ?: return null
        val blockOff = blockOffStr.toIntOrNull() ?: return null

        // 3. 解析模式与 Burst 参数
        val isBurstSelected = toggleMode.checkedButtonId == R.id.btn_mode_burst
        var burstFreq = 0

        if (isBurstSelected) {
            val burstFreqStr = etBurstFreq.text.toString()
            if (burstFreqStr.isEmpty()) return null
            burstFreq = burstFreqStr.toIntOrNull() ?: return null
        }

        // 4. 构建对象
        val cycles = if (isBurstSelected) etBurstCycles.text.toString().toIntOrNull() ?: return null else 0
        val values = mapOf("type" to if (isBurstSelected) 1.0 else 0.0,
            "freq" to freq.toDouble(), "pw" to width.toDouble(), "bn" to cycles.toDouble(),
            "bfreq" to burstFreq.toDouble(), "on" to blockOn * 1000000.0, "off" to blockOff * 1000000.0)
        try { com.example.platform.sj01.Sj01ModeValidation.validate(values, 20) }
        catch (error: IllegalArgumentException) { etFreq.error = error.message ?: "参数组合超出设备范围"; return null }
        return StimParam(
            freq = freq,
            pulseWidth = width,
            mode = if (isBurstSelected) StimMode.BURST else StimMode.TONIC,
            burstFreq = burstFreq,
            burstCycles = cycles,
            blockOnTime = blockOn,   // UI 的 OnTime 映射为宏观 BlockOn
            blockOffTime = blockOff, // UI 的 OffTime 映射为宏观 BlockOff
            // 以下参数 UI 未提供输入，使用默认值或由外部逻辑后续设置
            currentIntensity = 0,
            durationMinutes = 20
        )
    }

    /**
     * 回填数据 (用于加载默认配置或历史配置)
     */
    fun setParams(params: StimParam) {
        etFreq.setText(params.freq.toString())
        etWidth.setText(params.pulseWidth.toString())
        etOnTime.setText(params.blockOnTime.toString())
        etOffTime.setText(params.blockOffTime.toString())
        etBurstCycles.setText(params.burstCycles.toString())

        if (params.mode == StimMode.BURST) {
            toggleMode.check(R.id.btn_mode_burst)
            // 显示 Burst 频率
            etBurstFreq.setText(params.burstFreq.toString())
            layoutBurstOptions.isVisible = true
        } else {
            toggleMode.check(R.id.btn_mode_tonic)
            layoutBurstOptions.isVisible = false
            // 如果切回 Tonic，Burst 频率输入框可以清空或保留上次的值，视需求而定
        }
    }

    /**
     * 禁用/启用编辑 (例如在运行时只能看不能改)
     */
    fun setEditable(editable: Boolean) {
        etFreq.isEnabled = editable
        etWidth.isEnabled = editable
        etOnTime.isEnabled = editable
        etOffTime.isEnabled = editable
        etBurstFreq.isEnabled = editable
        etBurstCycles.isEnabled = editable

        for (i in 0 until toggleMode.childCount) {
            toggleMode.getChildAt(i).isEnabled = editable
        }
    }
}
