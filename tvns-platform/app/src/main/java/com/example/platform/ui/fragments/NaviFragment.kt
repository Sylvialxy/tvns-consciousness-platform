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
        // 跳转到设备界面
        view.findViewById<MaterialCardView>(R.id.device_layout).setOnClickListener {
            mainActivity.showDeviceFragment()
        }

        // 跳转到设置界面
        view.findViewById<MaterialCardView>(R.id.preset_layout).setOnClickListener {
            mainActivity.showPresetFragment()
        }

        // 跳转到基线采集界面
        view.findViewById<MaterialCardView>(R.id.baseline_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.BASE)
        }

        // 跳转到干预会话界面
        view.findViewById<MaterialCardView>(R.id.session_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.tVNS)
        }

        // 跳转到反馈训练界面
        view.findViewById<MaterialCardView>(R.id.feedback_card).setOnClickListener {
            mainActivity.onModeChanged(AppMode.HRVB)
        }

        // 跳转到tVNS实验界面
        view.findViewById<MaterialCardView>(R.id.experiment_card).setOnClickListener {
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
