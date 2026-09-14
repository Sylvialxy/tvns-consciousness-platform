package com.example.platform.ui.fragments

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.iwgang.countdownview.CountdownView
import com.example.platform.R
import com.example.platform.viewmodel.MainViewModel
import com.example.platform.ui.widgets.EcgView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import androidx.fragment.app.activityViewModels

class BaseFragment : Fragment() {

    // 视图控件
    private var ecgView: EcgView? = null
    private var countdownView: CountdownView? = null
    private var btnReturn: MaterialButton? = null
    private var restText: TextView? = null
    private var breathText: TextView? = null

    // 动画对象 (持有引用以便销毁时取消)
    private var restAnimator: ObjectAnimator? = null
    private var breathAnimator: ObjectAnimator? = null

    // 采集时长 (5分钟)
    private val COLLECTION_DURATION = 5 * 60 * 1000L

    // Handler 用于处理倒计时结束后的逻辑
    private val handler = Handler(Looper.getMainLooper())
    private val finishRunnable = Runnable {
        // 采集结束逻辑
        onCollectionFinished()
    }

    private val viewModel: MainViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // 加载布局 (请确保 XML 文件名正确，例如 fragment_baseline.xml 或复用 dialog_relax.xml)
        return inflater.inflate(R.layout.fragment_base, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)

        // 订阅波形流
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.liveWaveform.collect { voltageArray ->
                    // 这里的 voltageArray 已经是消除 DC 后的数据
                    // 转为 List 或直接传入 View
                    ecgView?.addDataList(voltageArray.toList())
                }
            }
        }
    }

    private fun initView(view: View) {
        countdownView = view.findViewById(R.id.count_down_view)
        restText = view.findViewById(R.id.rest_text)
        breathText = view.findViewById(R.id.breath_text)
        btnReturn = view.findViewById(R.id.btn_return) // 假设你的布局里加了这个ID

        // --- 初始化心电图控件 ---
        ecgView = view.findViewById(R.id.ecgView)
        ecgView?.setSampleRate(250)
        ecgView?.setRange(-0.3f, 0.7f)

        // --- 设置倒计时监听 ---
        countdownView?.setOnCountdownEndListener {
            onCollectionFinished()
        }

        // --- 返回按钮逻辑 ---
        btnReturn?.setOnClickListener {
            // 退出 Fragment
            parentFragmentManager.popBackStack()
        }
    }

    /**
     * Fragment 可见时调用 (每次进入或切回来都会触发)
     * 在这里重置计时和状态
     */
    override fun onResume() {
        super.onResume()
        startCollection()
    }

    /**
     * Fragment 不可见时调用
     * 在这里暂停/停止动画和逻辑
     */
    override fun onPause() {
        super.onPause()
        stopCollection()
    }

    private fun startCollection() {
        // 1. 重置并启动倒计时
        // 增加 300ms 缓冲，防止 UI 跳变
        countdownView?.start(COLLECTION_DURATION + 300L)

        // 2. 启动呼吸动画
        startBreathAnimation()

        // 3. 移除之前的结束回调 (防止重复)
        handler.removeCallbacks(finishRunnable)
        // 设定新的结束回调 (双重保险，防止 CountdownView 回调失效)
        handler.postDelayed(finishRunnable, COLLECTION_DURATION)

        // 4. 清空波形，准备接收新数据
        // ecgView?.clearData()
    }

    private fun stopCollection() {
        // 1. 停止倒计时
        countdownView?.stop()

        // 2. 移除 Handler 回调
        handler.removeCallbacks(finishRunnable)

        // 3. 停止动画
        restAnimator?.cancel()
        breathAnimator?.cancel()

    }

    private fun onCollectionFinished() {
        // 防止在 Fragment 销毁后调用 UI
        if (!isAdded) return

        Toast.makeText(context, "基线采集完成", Toast.LENGTH_SHORT).show()

        // 可以在这里跳转到报告页面，或者自动退出
        parentFragmentManager.popBackStack()
    }

    private fun startBreathAnimation() {
        restText?.let {
            restAnimator = createBreathingAnimator(it, 6000)
            restAnimator?.start()
        }
        breathText?.let {
            breathAnimator = createBreathingAnimator(it, 8000)
            breathAnimator?.start()
        }
    }

    private fun createBreathingAnimator(target: View, duration: Long): ObjectAnimator {
        val animator = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.05f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.05f, 1f)
        )
        animator.duration = duration
        animator.repeatCount = ObjectAnimator.INFINITE
        animator.interpolator = LinearInterpolator()
        return animator
    }

}
