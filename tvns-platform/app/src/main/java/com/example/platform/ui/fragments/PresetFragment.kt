package com.example.platform.ui.fragments

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.example.platform.R
import com.example.platform.logic.strategy.InterventionConfig
import com.example.platform.tvns.StimParam
import com.example.platform.ui.widgets.StimParamView
import com.example.platform.viewmodel.MainViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class PresetFragment : Fragment() {

    private val viewModel : MainViewModel by activityViewModels()
    // --- 视图控件变量声明 ---
    private lateinit var cgStrategies: ChipGroup

    // 容器布局
    private lateinit var layoutDualConfig: LinearLayout
    private lateinit var layoutLoopConfig: LinearLayout
    private lateinit var layoutSingleConfig: LinearLayout

    // 特定控件
    private lateinit var tilLoopInterval: TextInputLayout
    private lateinit var loopIntervalText: TextInputEditText
    private lateinit var cardThresholdLimits: MaterialCardView
    private lateinit var tvSingleHint: TextView

    // 自定义参数视图 (StimulationParamView)
    private lateinit var paramViewEnhanced: StimParamView
    private lateinit var paramViewMaintenance: StimParamView
    private lateinit var paramViewSingle: StimParamView


    // 按钮
    private lateinit var btnConfirm: MaterialButton

    // 新增/修改变量
    private lateinit var etLoopCount: EditText
    private lateinit var btnGenerateLoop: Button
    private lateinit var llLoopContainer: LinearLayout

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_preset, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initViews(view)
        setupListeners()

        // 默认选中第一个策略 (固定单参数)
        updateUIForStrategy(R.id.chip_fixed)
    }

    private fun initViews(view: View) {
        cgStrategies = view.findViewById(R.id.cg_strategies)

        layoutDualConfig = view.findViewById(R.id.layout_dual_param_config)
        layoutLoopConfig = view.findViewById(R.id.layout_loop_config)
        layoutSingleConfig = view.findViewById(R.id.layout_single_config)

        tilLoopInterval = view.findViewById(R.id.til_loop_interval)
        loopIntervalText = view.findViewById(R.id.et_loop_interval)

        cardThresholdLimits = view.findViewById(R.id.card_threshold_limits)
        tvSingleHint = view.findViewById(R.id.tv_single_hint)

        paramViewEnhanced = view.findViewById(R.id.param_view_enhanced)
        paramViewMaintenance = view.findViewById(R.id.param_view_maintenance)

        paramViewSingle = view.findViewById(R.id.include_param_single)

        layoutLoopConfig = view.findViewById(R.id.layout_loop_config)
        etLoopCount = view.findViewById(R.id.et_loop_count)
        btnGenerateLoop = view.findViewById(R.id.btn_generate_loop)
        llLoopContainer = view.findViewById(R.id.ll_loop_container)

        btnConfirm = view.findViewById(R.id.btn_confirm)
    }

    private fun setupListeners() {
        // 1. 监听策略切换
        cgStrategies.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            updateUIForStrategy(checkedId)
        }

        // 2. 监听保存/连接按钮
        btnConfirm.setOnClickListener{
            handleSaveConfig()
            popFragment()
        }

        // 点击生成按钮 -> 动态添加 View
        btnGenerateLoop.setOnClickListener {
            generateLoopViews()
            // 收起键盘
            val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view?.windowToken, 0)
        }
    }

    private fun popFragment() {
        requireActivity().supportFragmentManager.popBackStack()
    }

    /**
     * 核心逻辑：根据选中的 Strategy ID 切换 UI 显示状态
     */
    private fun updateUIForStrategy(strategyId: Int) {
        // Step 1: 先全部隐藏 (Reset)
        layoutDualConfig.isVisible = false
        layoutLoopConfig.isVisible = false
        layoutSingleConfig.isVisible = false
        tilLoopInterval.isVisible = false // 轮询间隔输入框
        cardThresholdLimits.isVisible = false // 阈值基线设置卡片

        // Step 2: 根据 ID 显示特定部分并设置文案
        when (strategyId) {
            R.id.chip_fixed -> {
                // --- 固定单参数 ---
                layoutSingleConfig.isVisible = true
                paramViewSingle.setTitle("固定刺激参数")
                tvSingleHint.text = "请设置全程使用的固定刺激参数"
            }

            R.id.chip_loop -> {
                // --- 多参数轮询 ---
                layoutLoopConfig.isVisible = true
                tilLoopInterval.isVisible = true // 显示轮询间隔
            }

            R.id.chip_threshold -> {
                // --- 状态阈值策略 ---
                layoutDualConfig.isVisible = true
                cardThresholdLimits.isVisible = true // 需要显示基线设置(上下限)
                // 设置双参数的含义
                paramViewEnhanced.setTitle("参数组 A（阈值未满足）")
                paramViewMaintenance.setTitle("参数组 B（阈值满足）")
            }

            R.id.chip_trend -> {
                // --- 趋势跟踪策略 ---
                layoutDualConfig.isVisible = true
                cardThresholdLimits.isVisible = false // 趋势策略不需要手动设基线

                // 设置双参数的含义
                paramViewEnhanced.setTitle("参数组 A（RMSSD 下降趋势）")
                paramViewMaintenance.setTitle("参数组 B（RMSSD 上升趋势）")
            }

            R.id.chip_bayes -> {
                // --- 最优参数预测 ---
                layoutSingleConfig.isVisible = true
                paramViewSingle.setTitle("初始探索参数")
                tvSingleHint.text = "以 RMSSD 为算法目标探索频率参数；意识变化需另行临床评估。"
            }
        }
    }

    /**
     * 核心逻辑：根据输入的数字，动态向容器中添加 StimulationParamView
     */
    private fun generateLoopViews() {
        val countStr = etLoopCount.text.toString()
        val count = countStr.toIntOrNull() ?: 0

        // 限制一下最大数量，防止卡顿
        if (count > 10) {
            Toast.makeText(context, "最多支持10组参数", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. 清空旧视图
        llLoopContainer.removeAllViews()

        if (count <= 0) return

        // 2. 循环添加新视图
        for (i in 1..count) {
            val paramView = StimParamView(requireContext())

            // 设置标题
            paramView.setTitle("第 $i 阶段参数配置")

            // 设置 LayoutParams (增加间距)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.bottomMargin = dpToPx(16) // 16dp 的间距
            paramView.layoutParams = params

            // 添加到容器
            llLoopContainer.addView(paramView)
        }
    }

    // 辅助工具: dp 转 px
    private fun dpToPx(dp: Int): Int {
        val density = resources.displayMetrics.density
        return (dp * density).toInt()
    }

    /**
     * 处理保存逻辑 (演示如何获取数据)
     */
    // 假设你有一个 SharedViewModel 或者通过 Activity 获取 Manager
    // private val viewModel: MainViewModel by activityViewModels()

    private fun handleSaveConfig() {
        val selectedId = cgStrategies.checkedChipId

        // 准备配置对象，默认为 null
        val config: InterventionConfig? = when (selectedId) {

            // 1. 固定单参数 & 2. 贝叶斯 (UI 布局共用 paramViewSingle)
            R.id.chip_fixed, R.id.chip_bayes -> {
                val params = paramViewSingle.getParams()
                if (params == null) {
                    Toast.makeText(context, "请补全基础参数配置", Toast.LENGTH_SHORT).show()
                    return
                }

                if (selectedId == R.id.chip_fixed) {
                    InterventionConfig.Fixed(params)
                } else {
                    InterventionConfig.Bayes(params)
                }
            }

            // 3. 状态阈值 & 4. 趋势跟踪 (UI 布局共用 Enhanced/Maintenance 视图)
            R.id.chip_threshold, R.id.chip_trend -> {
                val enhanced = paramViewEnhanced.getParams()
                val maintenance = paramViewMaintenance.getParams()

                if (enhanced == null || maintenance == null) {
                    Toast.makeText(context, "请补全参数组 A 和参数组 B", Toast.LENGTH_SHORT).show()
                    return // 返回 null, 此时 config 类型推断需要注意，这里直接 return 结束方法
                }

                if (selectedId == R.id.chip_threshold) {
                    InterventionConfig.Threshold(enhanced, maintenance)
                } else {
                    InterventionConfig.Trend(enhanced, maintenance)
                }
            }

            // 5. 多参数轮询 (遍历 llLoopContainer)
            R.id.chip_loop -> {
                val loopDataList = mutableListOf<StimParam>()
                var isValid = true

                val interval = loopIntervalText.text.toString().toInt()

                if (interval == 0)
                    isValid = false

                // 遍历容器子 View
                for (i in 0 until llLoopContainer.childCount) {
                    val child = llLoopContainer.getChildAt(i)
                    if (child is StimParamView) {
                        val params = child.getParams()
                        if (params == null) {
                            Toast.makeText(context, "请补全第 ${i + 1} 组轮询参数", Toast.LENGTH_SHORT).show()
                            isValid = false
                            break // 跳出循环
                        }
                        // 可以在这里强制设置 mode 为 Loop 下的特定配置，或者信任 UI
                        loopDataList.add(params)
                    }
                }

                if (!isValid) return // 校验失败直接返回

                if (loopDataList.isEmpty()) {
                    Toast.makeText(context, "请至少添加一组轮询参数", Toast.LENGTH_SHORT).show()
                    return
                }

                InterventionConfig.Loop(loopDataList,interval)
            }

            else -> {
                Toast.makeText(context, "请选择一种干预模式", Toast.LENGTH_SHORT).show()
                null
            }
        }

        // 如果 config 生成成功，交给 Manager 处理
        if (config != null) {
            // 假设 MainActivity 中有 interventionManager 实例
            // 或者通过 ViewModel:
            viewModel.interventionManager.applyConfig(config)
            Toast.makeText(context, "策略已配置；启动时将停止、保存并回读参数，再开启新疗程", Toast.LENGTH_LONG).show()
            // 可选：自动跳转或关闭 Fragment
            // dismiss()
        }
    }
}
