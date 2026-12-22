package com.example.platform.ui.fragments

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode
import com.google.android.material.card.MaterialCardView

class NaviFragment : Fragment() {

    private lateinit var mainActivity: MainActivity

    override fun onAttach(context: Context) {
        super.onAttach(context)
        // 强制转换 context 为 MainActivity
        mainActivity = context as MainActivity
    }

    override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View? {
    return inflater.inflate(R.layout.fragment_navi, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initEvent(view)
    }

    override fun onResume() {
        super.onResume()
        mainActivity.onModeChanged(AppMode.IDLE)
    }

    private fun initEvent(view: View) {
        val guide=view.findViewById<android.widget.TextView>(R.id.home_guide_steps)
        val text=android.text.SpannableString(guide.text)
        val start=text.indexOf("连接设备")
        if(start>=0)text.setSpan(object:android.text.style.ClickableSpan() {
            override fun onClick(widget:View) { mainActivity.showDeviceFragment() }
            override fun updateDrawState(ds:android.text.TextPaint) { ds.color=android.graphics.Color.parseColor("#1D4ED8");ds.isUnderlineText=true }
        },start,start+4,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        guide.text=text;guide.movementMethod=android.text.method.LinkMovementMethod.getInstance()
        // 跳转到设置界面
        view.findViewById<MaterialCardView>(R.id.preset_layout).setOnClickListener {
            mainActivity.showPresetFragment()
        }

        // 跳转到干预会话界面
        view.findViewById<MaterialCardView>(R.id.session_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.tVNS)
        }

        // 跳转到反馈训练界面
        view.findViewById<MaterialCardView>(R.id.feedback_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.HRVB)
        }

        // 主要入口：直接进入可切换指标的反馈闭环
        view.findViewById<MaterialCardView>(R.id.experiment_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.HEART_RATE_TRIGGER)
        }

        view.findViewById<MaterialCardView>(R.id.rmssd_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.EXPERIMENT)
        }

        view.findViewById<MaterialCardView>(R.id.records_card).setOnClickListener {
            mainActivity.showTreatmentRecordsFragment()
        }
    }

    companion object {
        val TAG: String = NaviFragment::class.java.simpleName
    }
}
