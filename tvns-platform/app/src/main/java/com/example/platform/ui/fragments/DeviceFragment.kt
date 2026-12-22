package com.example.platform.ui.fragments

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels // 需要 fragment-ktx 依赖
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.viewmodel.DeviceViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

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
    private lateinit var btnBluetoothScan: MaterialButton
    private lateinit var btnConnectECG: MaterialButton
    private lateinit var btnConnectVNS: MaterialButton
    private lateinit var btnDisconnectVNS: MaterialButton
    private lateinit var btnCollect: MaterialButton
    private lateinit var btnStopCollect: MaterialButton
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initEvent()
        channelChipGroup.visibility = View.GONE
        btnConnectVNS.text = "连接 / 配置刺激设备"
        fun filled(button: MaterialButton, color: String) {
            button.backgroundTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(android.graphics.Color.parseColor(color),android.graphics.Color.WHITE,0.90f), android.graphics.Color.parseColor(color)))
            button.setTextColor(android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
                intArrayOf(android.graphics.Color.parseColor(color),android.graphics.Color.WHITE)))
            button.strokeWidth = 0
            button.cornerRadius = (12 * resources.displayMetrics.density).toInt()
            button.isAllCaps = false
        }
        filled(btnConnectECG, "#2563EB")
        filled(btnConnectVNS, "#2563EB")
        filled(btnCollect, "#0F766E")
        filled(btnStopCollect, "#BE123C")
        filled(btnBluetoothScan, "#334155")
        btnBluetoothScan.visibility = View.GONE
        btnDisconnectVNS = MaterialButton(requireContext()).apply {
            text = "停止并断开连接"
            visibility = View.GONE
            (btnConnectVNS.parent as android.widget.LinearLayout).addView(this,
                android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        filled(btnDisconnectVNS, "#BE123C")
        btnDisconnectVNS.setOnClickListener {
            btnDisconnectVNS.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try { mainActivity.disconnectStimulatorConfirmed() }
                catch (error: Exception) {
                    android.widget.Toast.makeText(context, "未断开：${error.message}", android.widget.Toast.LENGTH_LONG).show()
                } finally { btnDisconnectVNS.isEnabled = true }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val wristConnected = viewModel.device1Connected.value == true
                    val collecting = mainActivity.isWristbandCollecting()
                    btnConnectECG.text = if (wristConnected) "断开腕带" else "连接腕带"
                    btnCollect.isEnabled = wristConnected && !collecting
                    btnStopCollect.isEnabled = wristConnected && collecting
                    device1Connected.text = if (wristConnected && collecting) "采集中" else if (wristConnected) "已连接" else "未连接"
                    val stimConnected = mainActivity.tvnsController.status.value != null
                    btnConnectVNS.text = if (stimConnected) "配置刺激设备" else "连接刺激设备"
                    btnDisconnectVNS.visibility = if (stimConnected) View.VISIBLE else View.GONE
                    device2Connected.text = if (stimConnected) "已连接" else "未连接"
                    statusColor(device2Connected, stimConnected)
                    delay(500)
                }
            }
        }
        btnBluetoothScan.iconTint = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
        // Diagnostic payloads remain available without filling the presentation screen.
        val diagnostics = listOf(wristbandStatistics, wristbandLatestHex, wristbandEcgStatistics, wristbandRecordingStatus)
        diagnostics.forEach { it.visibility = View.GONE }
        val parent = wristbandStatus.parent as android.widget.LinearLayout
        parent.addView(com.example.platform.ui.widgets.LiveAcquisitionPanel(this))
        parent.addView(TextView(requireContext()).apply {
            text = "查看采集详情 ▾"; textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#2563EB"))
            setPadding(0, 12, 0, 12)
            setOnClickListener {
                val show = diagnostics.first().visibility != View.VISIBLE
                diagnostics.forEach { it.visibility = if (show) View.VISIBLE else View.GONE }
                text = if (show) "收起采集详情 ▴" else "查看采集详情 ▾"
            }
        })
    }

    private fun initView(view: View) {
        // 使用 apply 块或者直接赋值均可，这里保持简单清晰
        btnBluetoothScan = view.findViewById(R.id.bluetooth_scan)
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

        // 同步当前通道状态到 UI（显式处理所有通道，确保默认1通道）
        when (mainActivity.tvnsController.channel) {
            0x01.toByte() -> channelChipGroup.check(R.id.chip_channel_1)
            0x02.toByte() -> channelChipGroup.check(R.id.chip_channel_2)
            0x04.toByte() -> channelChipGroup.check(R.id.chip_channel_3)
        }
    }

    private fun initEvent() {
        // Lambda 表达式简化点击事件
        btnBluetoothScan.setOnClickListener { mainActivity.checkAndRequestPermissions() }
        btnConnectECG.setOnClickListener {
            if (viewModel.device1Connected.value == true) mainActivity.disconnectWristband()
            else mainActivity.connectECGDevice()
        }
        btnConnectVNS.setOnClickListener { mainActivity.connectVNSDevice() }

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

        // 局部变量直接查找，不需要提升为成员变量
        requireView().findViewById<View>(R.id.btn_return).setOnClickListener {
            parentFragmentManager.popBackStack()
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
                // 这里自动处理了空安全，如果 isOnline 是 null，elvis 表达式会处理或者 == true 为 false
                device1State.text = if (isOnline == true) "已发现" else "未发现"
                statusColor(device1State, isOnline == true)
        }

        viewModel.device1Connected.observe(viewLifecycleOwner) { isConnected ->
                device1Connected.text = if (isConnected == true) "已连接" else "未连接"
                statusColor(device1Connected, isConnected == true)
                btnCollect.isEnabled = isConnected == true
                btnStopCollect.isEnabled = isConnected == true
        }

        viewModel.wristbandStatus.observe(viewLifecycleOwner) {
            wristbandStatus.text = it.substringBefore('（')
            wristbandStatus.contentDescription = it
        }
        viewModel.device2Name.observe(viewLifecycleOwner) { name ->
            requireView().findViewById<TextView>(R.id.stimulation_device_name).text =
                name?.takeIf { it.isNotBlank() }?.let { "设备：$it" } ?: "连接后查看设备参数与状态"
        }
        viewModel.wristbandStatistics.observe(viewLifecycleOwner) { wristbandStatistics.text = it }
        viewModel.wristbandLatestHex.observe(viewLifecycleOwner) { wristbandLatestHex.text = it }
        viewModel.wristbandEcgStatistics.observe(viewLifecycleOwner) { wristbandEcgStatistics.text = it }
        viewModel.wristbandRecordingStatus.observe(viewLifecycleOwner) { wristbandRecordingStatus.text = it }

        // Device 2 状态
        viewModel.device2Online.observe(viewLifecycleOwner) { isOnline ->
                device2State.text = if (isOnline == true) "已发现" else "未发现"
                statusColor(device2State, isOnline == true)
        }

        viewModel.device2Connected.observe(viewLifecycleOwner) { isConnected ->
                device2Connected.text = if (isConnected == true) "已连接" else "未连接"
                statusColor(device2Connected, isConnected == true)
        }
    }
    private fun statusColor(label: TextView, positive: Boolean) {
        label.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 16 * resources.displayMetrics.density
            setColor(android.graphics.Color.parseColor(if (positive) "#DCFCE7" else "#FFF1F2"))
            setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1),
                android.graphics.Color.parseColor(if (positive) "#86EFAC" else "#FECDD3"))
        }
        label.setTextColor(android.graphics.Color.parseColor(if (positive) "#166534" else "#9F1239"))
        label.elevation = 0f
        label.translationZ = 0f
    }
}
