package com.example.platform.ui.fragments

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels // 需要 fragment-ktx 依赖
import androidx.core.content.ContextCompat
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.viewmodel.DeviceViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup

// 1. 直接在构造函数中传入 layout ID，省去 onCreateView
class DeviceFragment : Fragment(R.layout.fragment_device) {

    // 2. 使用 KTX 委托初始化 ViewModel，自动绑定到 Activity 作用域，实现共享
    private val viewModel: DeviceViewModel by activityViewModels()

    // 3. 快捷获取 MainActivity 的属性，避免在 onAttach 中手动强转
    private val mainActivity: MainActivity
    get() = requireActivity() as MainActivity

    companion object {
        private const val TAG = "DeviceFragment"
    }

    // 视图控件声明
    private lateinit var btnConnectECG: MaterialButton
    private lateinit var btnConnectVNS: MaterialButton
    private lateinit var btnCollect: MaterialButton
    private lateinit var btnStopCollect: MaterialButton
    private lateinit var btnConnectCatEye: MaterialButton
    private lateinit var btnStartCatEye: MaterialButton
    private lateinit var btnStopCatEye: MaterialButton
    private lateinit var channelChipGroup: ChipGroup

    private lateinit var device1State: TextView
    private lateinit var device1Connected: TextView
    private lateinit var device2State: TextView
    private lateinit var device2Connected: TextView
    private lateinit var wristbandStatus: TextView
    private lateinit var wristbandStatistics: TextView
    private lateinit var wristbandLatestHex: TextView
    private lateinit var wristbandEcgStatistics: TextView
    private lateinit var wristbandRecordingStatus: TextView
    private lateinit var catEyeStatus: TextView
    private lateinit var catEyeStatistics: TextView
    private lateinit var catEyeLatestHex: TextView
    private lateinit var catEyeEegStatistics: TextView

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initEvent()
    }

    private fun initView(view: View) {
        // 使用 apply 块或者直接赋值均可，这里保持简单清晰
        btnConnectECG = view.findViewById(R.id.btn_connect_device1)
        btnConnectVNS = view.findViewById(R.id.btn_connect_device2)
        btnCollect = view.findViewById(R.id.btn_collect_device1)
        btnStopCollect = view.findViewById(R.id.btn_stop_collect_device1)
        device1State = view.findViewById(R.id.device1_state)
        device1Connected = view.findViewById(R.id.device1_connected_text)
        device2State = view.findViewById(R.id.device2_state)
        device2Connected = view.findViewById(R.id.device2_connected_text)
        channelChipGroup = view.findViewById(R.id.channel_chip_group)
        wristbandStatus = view.findViewById(R.id.wristband_status)
        wristbandStatistics = view.findViewById(R.id.wristband_statistics)
        wristbandLatestHex = view.findViewById(R.id.wristband_latest_hex)
        wristbandEcgStatistics = view.findViewById(R.id.wristband_ecg_statistics)
        wristbandRecordingStatus = view.findViewById(R.id.wristband_recording_status)
        btnConnectCatEye = view.findViewById(R.id.btn_connect_cateye)
        btnStartCatEye = view.findViewById(R.id.btn_start_cateye)
        btnStopCatEye = view.findViewById(R.id.btn_stop_cateye)
        catEyeStatus = view.findViewById(R.id.cateye_status)
        catEyeStatistics = view.findViewById(R.id.cateye_statistics)
        catEyeLatestHex = view.findViewById(R.id.cateye_latest_hex)
        catEyeEegStatistics = view.findViewById(R.id.cateye_eeg_statistics)

        // 同步当前通道状态到 UI（显式处理所有通道，确保默认1通道）
        when (mainActivity.tvnsController.channel) {
            0x01.toByte() -> channelChipGroup.check(R.id.chip_channel_1)
            0x02.toByte() -> channelChipGroup.check(R.id.chip_channel_2)
            0x04.toByte() -> channelChipGroup.check(R.id.chip_channel_3)
        }
    }

    private fun initEvent() {
        // Lambda 表达式简化点击事件
        btnConnectECG.setOnClickListener { mainActivity.connectECGDevice() }
        btnConnectVNS.setOnClickListener { mainActivity.connectVNSDevice() }
        btnConnectCatEye.setOnClickListener { mainActivity.connectCatEyeDevice() }
        btnStartCatEye.setOnClickListener { mainActivity.ctrlCatEyeCollect(true) }
        btnStopCatEye.setOnClickListener { mainActivity.ctrlCatEyeCollect(false) }

        channelChipGroup.setOnCheckedChangeListener { _, checkedId ->
            val newChannel = when (checkedId) {
                R.id.chip_channel_1 -> 0x01.toByte()
                R.id.chip_channel_2 -> 0x02.toByte()
                R.id.chip_channel_3 -> 0x04.toByte()
                else -> return@setOnCheckedChangeListener
            }
            mainActivity.tvnsController.channel = newChannel
            Log.i(TAG, "刺激通道切换: 0x${String.format("%02X", newChannel)}")
        }

        // 4. 简化 Boolean 判断：Kotlin 中 Nullable Boolean 直接 == true 即可，无需 Boolean.TRUE.equals
        btnCollect.setOnClickListener {
            if (viewModel.device1Connected.value == true) {
                mainActivity.ctrlECGCollect(true)
            }
        }

        btnStopCollect.setOnClickListener {
            if (viewModel.device1Connected.value == true) {
                mainActivity.ctrlECGCollect(false)
            }
        }

        // 5. 观察 LiveData
        observeViewModel()
    }

    private fun observeViewModel() {
        // Device 1 状态
        viewModel.device1Online.observe(viewLifecycleOwner) { isOnline ->
                updateStatusTag(device1State, isOnline == true, "设备在线", "设备离线")
        }

        viewModel.device1Connected.observe(viewLifecycleOwner) { isConnected ->
                updateStatusTag(device1Connected, isConnected == true, "已连接", "未连接")
                btnCollect.isEnabled = isConnected == true
                btnStopCollect.isEnabled = isConnected == true
        }

        viewModel.wristbandStatus.observe(viewLifecycleOwner) { wristbandStatus.text = it }
        viewModel.wristbandStatistics.observe(viewLifecycleOwner) { wristbandStatistics.text = it }
        viewModel.wristbandLatestHex.observe(viewLifecycleOwner) { wristbandLatestHex.text = it }
        viewModel.wristbandEcgStatistics.observe(viewLifecycleOwner) { wristbandEcgStatistics.text = it }
        viewModel.wristbandRecordingStatus.observe(viewLifecycleOwner) { wristbandRecordingStatus.text = it }
        viewModel.catEyeReady.observe(viewLifecycleOwner) { ready ->
            btnStartCatEye.isEnabled = ready == true
            btnStopCatEye.isEnabled = ready == true
            catEyeStatus.setTextColor(ContextCompat.getColor(
                requireContext(),
                if (ready == true) R.color.medical_green else R.color.text_primary
            ))
        }
        viewModel.catEyeStatus.observe(viewLifecycleOwner) { catEyeStatus.text = it }
        viewModel.catEyeStatistics.observe(viewLifecycleOwner) { catEyeStatistics.text = it }
        viewModel.catEyeLatestHex.observe(viewLifecycleOwner) { catEyeLatestHex.text = it }
        viewModel.catEyeEegStatistics.observe(viewLifecycleOwner) { catEyeEegStatistics.text = it }

        // Device 2 状态
        viewModel.device2Online.observe(viewLifecycleOwner) { isOnline ->
                updateStatusTag(device2State, isOnline == true, "设备在线", "设备离线")
        }

        viewModel.device2Connected.observe(viewLifecycleOwner) { isConnected ->
                updateStatusTag(device2Connected, isConnected == true, "已连接", "未连接")
        }
    }

    private fun updateStatusTag(view: TextView, active: Boolean, activeText: String, inactiveText: String) {
        view.text = if (active) activeText else inactiveText
        view.setBackgroundResource(if (active) R.drawable.bg_status_tag_online else R.drawable.bg_status_tag_offline)
        view.setTextColor(ContextCompat.getColor(requireContext(), R.color.white))
    }
}
