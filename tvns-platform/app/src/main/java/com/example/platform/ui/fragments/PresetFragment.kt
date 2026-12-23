package com.example.platform.ui.fragments

import android.content.Context
import androidx.core.view.doOnPreDraw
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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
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
    private val paramViewEnhanced: StimParamView get()=parameterForm(R.id.param_view_enhanced)
    private val paramViewMaintenance: StimParamView get()=parameterForm(R.id.param_view_maintenance)
    private val paramViewSingle: StimParamView get()=parameterForm(R.id.include_param_single)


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
        view.findViewById<View>(R.id.chip_loop).visibility=View.GONE
        view.findViewById<View>(R.id.chip_bayes).visibility=View.GONE
        btnConfirm.isEnabled=false
        view.doOnPreDraw {
            viewLifecycleOwner.lifecycleScope.launch {
                suspend fun nextFrame()=kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c ->
                    view.postOnAnimation { if(c.isActive)c.resumeWith(Result.success(Unit)) }
                }
                if(arguments?.getBoolean("trendEntry")==true) {
                    nextFrame();paramViewEnhanced
                    nextFrame();paramViewMaintenance
                    cgStrategies.check(R.id.chip_trend);updateUIForStrategy(R.id.chip_trend)
                } else { nextFrame();updateUIForStrategy(R.id.chip_fixed) }
                setupListeners();btnConfirm.isEnabled=true;setupDeviceDefaults(view)
            }
        }
    }

    private fun parameterForm(id:Int):StimParamView {
        val holder=requireView().findViewById<android.widget.FrameLayout>(id)
        return (holder.getChildAt(0) as? StimParamView) ?: StimParamView(requireContext()).also {
            holder.addView(it,android.widget.FrameLayout.LayoutParams(-1,-2))
        }
    }

    private fun activeParameterForms():List<StimParamView> =
        if(cgStrategies.checkedChipId in listOf(R.id.chip_fixed,R.id.chip_bayes))listOf(paramViewSingle)
        else listOf(paramViewEnhanced,paramViewMaintenance)

    private fun setupDeviceDefaults(root:View) {
        val main=requireActivity() as com.example.platform.controller.MainActivity
        val content=(root.findViewById<androidx.core.widget.NestedScrollView>(R.id.scroll_content))
        val holder=content.getChildAt(0) as LinearLayout
        val box=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
        val status=TextView(requireContext()).apply { text="正在读取设备参数（不会启动刺激）";textSize=12f;setPadding(8,8,8,8) }
        box.addView(status)
        fun row()=LinearLayout(requireContext()).also { box.addView(it) }
        val controls=row()
        fun button(parent:LinearLayout,title:String)=MaterialButton(requireContext()).apply {
            text=title;isAllCaps=false;textSize=12f
            val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
            setTextColor(android.content.res.ColorStateList(states,intArrayOf(
                android.graphics.Color.parseColor("#64748B"),android.graphics.Color.parseColor("#1D4ED8"))))
            backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(
                android.graphics.Color.parseColor("#E2E8F0"),android.graphics.Color.parseColor("#DBEAFE")))
            strokeColor=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#BFDBFE"))
            strokeWidth=(resources.displayMetrics.density).toInt().coerceAtLeast(1)
            cornerRadius=(10*resources.displayMetrics.density).toInt()
            if(android.os.Build.VERSION.SDK_INT>=29)isForceDarkAllowed=false
            parent.addView(this,LinearLayout.LayoutParams(0,-2,1f).apply {
                marginStart=(3*resources.displayMetrics.density).toInt()
                marginEnd=marginStart
            })
        }
        val reload=button(controls,"重新读取设备")
        val restore=button(controls,"恢复默认")
        val choices=row()
        val primary=button(choices,"固定 / 增强：待读取")
        val secondary=button(choices,"维持：待读取")
        holder.addView(box,0)
        var modes=emptyList<com.example.platform.sj01.Sj01Mode>()
        var defaults:Pair<StimParam,StimParam>?=null
        fun apply(a:StimParam,b:StimParam) {
            if(cgStrategies.checkedChipId in listOf(R.id.chip_fixed,R.id.chip_bayes))paramViewSingle.setParams(a)
            else {paramViewEnhanced.setParams(a);paramViewMaintenance.setParams(b)}
        }
        fun fill(mode:com.example.platform.sj01.Sj01Mode,first:Boolean) {
            try {
                val param=com.example.platform.sj01.StrategyModeDefaults.fromMode(mode)
                if(first) { if(cgStrategies.checkedChipId in listOf(R.id.chip_fixed,R.id.chip_bayes))paramViewSingle.setParams(param) else paramViewEnhanced.setParams(param);primary.text="固定 / 增强：模式 ${mode.id}" }
                else { paramViewMaintenance.setParams(param);secondary.text="维持：模式 ${mode.id}" }
                status.text="已回填模式 ${mode.id} 的可编辑参数 · 初始0档 · 确认仅保存表单配置"
            } catch(e:Exception) { Toast.makeText(context,e.message,Toast.LENGTH_LONG).show() }
        }
        fun choose(first:Boolean) {
            if(modes.isEmpty()) { Toast.makeText(context,"请先连接并读取设备",Toast.LENGTH_SHORT).show();return }
            android.app.AlertDialog.Builder(requireContext()).setTitle(if(first)"固定 / 增强型参数来源" else "维持型参数来源")
                .setItems(modes.map { it.label }.toTypedArray()) { _,i -> fill(modes[i],first) }.show()
        }
        primary.setOnClickListener { choose(true) };secondary.setOnClickListener { choose(false) }
        restore.setOnClickListener {
            val pair=defaults
            if(pair!=null) { apply(pair.first,pair.second);primary.text="固定 / 增强：设备默认";secondary.text="维持：设备默认" }
            else apply(StimParam(),StimParam())
            status.text=if(pair==null)"已恢复项目默认：25 Hz / 200 μs / Tonic / 开30秒关30秒；未读取设备" else "已恢复本次读取的设备默认参数 · 初始0档"
        }
        fun read() {
            if(viewModel.interventionManager.running.value) { status.text="请先结束当前干预再读取配置";return }
            reload.isEnabled=false;restore.isEnabled=false;primary.isEnabled=false;secondary.isEnabled=false;btnConfirm.isEnabled=false
            val forms=activeParameterForms()
            forms.forEach { it.setEditable(false) }
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val (state,list)=main.tvnsController.readLoopSetup()
                    val a=list.firstOrNull { it.id==state.modeId } ?: error("未找到当前设备模式")
                    val b=list.firstOrNull { it.id!=a.id } ?: a
                    val aParam=com.example.platform.sj01.StrategyModeDefaults.fromMode(a)
                    val bParam=com.example.platform.sj01.StrategyModeDefaults.fromMode(b)
                    modes=list;defaults=aParam to bParam
                    apply(aParam,bParam);primary.text="固定 / 增强：模式 ${a.id}";secondary.text="维持：模式 ${b.id}"
                    status.text="已读取：固定/增强取模式 ${a.id}，维持取模式 ${b.id}；可更换来源或手动修改。初始0档。"
                } catch(e:Exception) { status.text="读取未完成：${e.message}。保留现有表单，可连接设备后重读。" }
                finally {
                    reload.isEnabled=true;restore.isEnabled=true;primary.isEnabled=true;secondary.isEnabled=true;btnConfirm.isEnabled=true
                    forms.forEach { it.setEditable(true) }
                }
            }
        }
        reload.setOnClickListener { read() }
        if(main.tvnsController.status.value!=null) read()
        else status.text="连接刺激设备后，可点击重新读取"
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
                paramViewEnhanced.setTitle("增强型参数 (状态较差)")
                paramViewMaintenance.setTitle("维持型参数 (状态较优)")
            }

            R.id.chip_trend -> {
                // --- 趋势跟踪策略 ---
                layoutDualConfig.isVisible = true
                cardThresholdLimits.isVisible = false // 趋势策略不需要手动设基线

                // 设置双参数的含义
                paramViewEnhanced.setTitle("增强型参数 (下降/平稳)")
                paramViewMaintenance.setTitle("维持型参数 (上升趋势)")
            }

            R.id.chip_bayes -> {
                // --- 最优参数预测 ---
                layoutSingleConfig.isVisible = true
                paramViewSingle.setTitle("初始探索参数")
                tvSingleHint.text = "算法将以此参数为起点，自动寻找最优解"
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
                    Toast.makeText(context, "请补全[增强型]和[维持型]两组参数", Toast.LENGTH_SHORT).show()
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
            val minutes=view?.findViewById<EditText>(R.id.et_total_duration)?.text.toString().toIntOrNull()
            if(minutes==null || minutes !in 1..99) { Toast.makeText(context,"总时长须为1～99分钟",Toast.LENGTH_SHORT).show();return }
            when(config) {
                is InterventionConfig.Fixed -> config.param.durationMinutes=minutes
                is InterventionConfig.Threshold -> { config.enhancedParam.durationMinutes=minutes;config.maintenanceParam.durationMinutes=minutes }
                is InterventionConfig.Trend -> { config.enhancedParam.durationMinutes=minutes;config.maintenanceParam.durationMinutes=minutes }
                else -> return
            }
            if(viewModel.interventionManager.running.value) { Toast.makeText(context,"请先停止当前干预",Toast.LENGTH_SHORT).show();return }

            // 假设 MainActivity 中有 interventionManager 实例
            // 或者通过 ViewModel:
            viewModel.interventionManager.applyConfig(config)
            Toast.makeText(context, "策略已保存，请在干预页点击开始", Toast.LENGTH_SHORT).show()
            // 可选：自动跳转或关闭 Fragment
            if(arguments?.getBoolean("trendEntry")==true) (requireActivity() as com.example.platform.controller.MainActivity).onModeChanged(com.example.platform.logic.AppMode.tVNS) else popFragment()
        }
    }
}
