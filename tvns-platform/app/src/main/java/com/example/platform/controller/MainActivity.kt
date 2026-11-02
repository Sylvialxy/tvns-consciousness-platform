package com.example.platform.controller

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.example.platform.R
import com.example.platform.bluetooth.BleCallback
import com.example.platform.bluetooth.BleClient
import com.example.platform.sj01.Sj01Manager
import com.example.platform.sj01.StimulationRole
import com.example.platform.sj01.Sj01DevicePicker
import com.example.platform.bluetooth.ByteUtil
import com.example.platform.logic.AppMode
import com.example.platform.plan.PlanExecutionManager
import com.example.platform.plan.AcquisitionRegistry
import com.example.platform.tvns.TvnsController
import com.example.platform.viewmodel.DeviceViewModel
import com.example.platform.ui.fragments.*
import com.example.platform.utils.Constants.REQUEST_CODE_PERMISSIONS
import com.example.platform.utils.FormattedTime
import com.example.platform.viewmodel.MainViewModel
import com.google.android.material.appbar.MaterialToolbar
import com.example.platform.wristband.WristbandBleClient
import com.example.platform.wristband.WristbandCallback
import com.example.platform.wristband.WristbandEcgFrame
import com.example.platform.wristband.WristbandSessionRecorder
import com.example.platform.wristband.WristbandCsvExporter
import com.example.platform.cateye.CatEyeAcquisitionService
import com.example.platform.cateye.CatEyeBleClient
import com.example.platform.cateye.CatEyeCallback
import com.example.platform.cateye.CatEyeEegFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId


@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity(), BleCallback, WristbandCallback, CatEyeCallback {
    // 管理各个页面
    private val deviceFragment = DeviceFragment()

    private val naviFragment = NaviFragment()
    private val hrvbFragment = HRVBFragment()
    private val baseFragment = BaseFragment()
    private val treatmentRecordsFragment = TreatmentRecordsFragment()

    // 蓝牙通信客户端
    private lateinit var bleClient: BleClient // 低功耗蓝牙客户端
    lateinit var stimulationDevices: Sj01Manager
        private set
    private var stimulationPicker: Sj01DevicePicker? = null
    private lateinit var wristbandClient: WristbandBleClient
    private lateinit var wristbandRecorder: WristbandSessionRecorder
    private lateinit var wristbandCsvExporter: WristbandCsvExporter
    private lateinit var catEyeClient: CatEyeBleClient

    // MVVM 架构
    private lateinit var deviceViewModel: DeviceViewModel
    private lateinit var mainViewModel : MainViewModel

    private var ecgDevice: BluetoothDevice? = null

    private var currentMode = AppMode.IDLE
    private var wristbandPermissionRequestPending = false
    private var catEyePermissionRequestPending = false
    private var stimulationPermissionRequestPending: StimulationRole? = null

    // 声明 Controller
    lateinit var tvnsController: TvnsController
        private set // 允许外部读取，禁止外部修改引用


    companion object {
        private const val TAG = "MainActivity"

        // 获取格式化后的本地时间（上海时区）
        fun getFormattedDateTime(): FormattedTime {
            // 获取当前的本地日期时间
            val localDateTime = LocalDateTime.now()
            // 转换为上海时区的 ZonedDateTime
            val zoneId = ZoneId.of("Asia/Shanghai")
            val zonedDateTime = localDateTime.atZone(zoneId)

            // 构建并返回 FormattedTime 对象
            return FormattedTime(
                zonedDateTime.year,
                zonedDateTime.monthValue,
                zonedDateTime.dayOfMonth,
                zonedDateTime.hour,
                zonedDateTime.minute,
                zonedDateTime.second
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // 保持屏幕常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (savedInstanceState == null) {
            initView()
        }
        initToolbar()

        // 蓝牙模块
        bleClient = BleClient(this)
        bleClient.setBleCallback(this)
        stimulationDevices = Sj01Manager.get(this)
        wristbandClient = WristbandBleClient(this, this)
        wristbandRecorder = WristbandSessionRecorder(this)
        wristbandCsvExporter = WristbandCsvExporter(this)
        // This client only scans. Connected clients belong to the foreground service.
        catEyeClient = CatEyeBleClient(this, this) { device ->
            CatEyeAcquisitionService.command(this, CatEyeAcquisitionService.CONNECT, device.address)
        }

        tvnsController = TvnsController(stimulationDevices)
        // VM
        deviceViewModel = ViewModelProvider(this)[DeviceViewModel::class.java]
        mainViewModel = ViewModelProvider(this)[MainViewModel::class.java]

        PlanExecutionManager.get(this)
        lifecycleScope.launch {
            stimulationDevices.state.collect { state ->
                deviceViewModel.setDevice2Connected(state.selected.ready)
                deviceViewModel.setDevice2Online(state.devices.any { it.ready })
            }
        }
    }

    private fun initView() {
        supportFragmentManager
            .beginTransaction()
            .replace(R.id.fragment_container, naviFragment)
            .commit()
    }

    private fun initToolbar() {
        // 1. 初始化 Toolbar
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        // 2. 设置标题 (XML中已设置，这里是为了保险或动态修改)
        supportActionBar?.title = getString(R.string.app_name)

        fun updateNavigationIcon() {
            supportActionBar?.setDisplayHomeAsUpEnabled(
                supportFragmentManager.backStackEntryCount > 0
            )
        }
        supportFragmentManager.addOnBackStackChangedListener { updateNavigationIcon() }
        updateNavigationIcon()

        toolbar.setNavigationOnClickListener {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            }
        }
    }

    // --- Fragment 管理 ---

    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager
                .beginTransaction()
                .replace(R.id.fragment_container, fragment)
                .addToBackStack(null)
                .commit()
    }

    fun showDeviceFragment() {
        loadFragment(deviceFragment)
    }

    fun showPresetFragment(deviceTest: Boolean = false) {
        loadFragment(PlanEditorFragment().apply { arguments = Bundle().apply { putBoolean("deviceTest", deviceTest) } })
    }

    fun showExecutionFragment() {
        mainViewModel.repository.switchMode(AppMode.tVNS)
        loadFragment(PlanMonitorFragment())
    }
    fun showPlanRecordsFragment() { loadFragment(PlanRecordsFragment()) }
    fun showCatEyeRecordsFragment() { loadFragment(CatEyeRecordsFragment()) }

    fun showTreatmentRecordsFragment() {
        loadFragment(treatmentRecordsFragment)
    }

    fun onModeChanged(mode: AppMode) {
        currentMode = mode

        // 【修复】：必须通知数据仓库切换模式，开启数据处理大门
        // 既然你在 onCreate 中用到了 mainViewModel.repository，这里直接调用
        if (mode != AppMode.IDLE || !PlanExecutionManager.get(this).active) mainViewModel.repository.switchMode(mode)

        when (currentMode) {
            AppMode.BASE -> loadFragment(baseFragment)
            AppMode.HRVB -> loadFragment(hrvbFragment)
            AppMode.tVNS -> loadFragment(PlanMonitorFragment())
            AppMode.EXPERIMENT -> loadFragment(PlanMonitorFragment())
            AppMode.IDLE -> {
                if (!PlanExecutionManager.get(this).active) mainViewModel.repository.switchMode(AppMode.IDLE)
            }
        }
    }

    // --- 蓝牙连接逻辑 ---

    fun connectECGDevice() {
        connectWristbandDevice()
    }

    private fun connectWristbandDevice() {
        val requiredPermissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        if (requiredPermissions.any {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }) {
            wristbandPermissionRequestPending = true
            ActivityCompat.requestPermissions(this, requiredPermissions, REQUEST_CODE_PERMISSIONS)
            return
        }
        if (!wristbandClient.isBluetoothEnabled()) {
            Toast.makeText(this, "请先打开蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        wristbandClient.searchDevice()
    }

    fun connectCatEyeDevice() {
        val requiredPermissions = mutableListOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        if (requiredPermissions.any {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }) {
            catEyePermissionRequestPending = true
            ActivityCompat.requestPermissions(this, requiredPermissions.toTypedArray(), REQUEST_CODE_PERMISSIONS)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // Notification denial does not prohibit BLE; request separately without blocking connection.
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4103)
        }
        if (!catEyeClient.isBluetoothEnabled()) {
            Toast.makeText(this, "请先打开蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        catEyeClient.searchDevice()
    }

    fun connectVNSDevice(role: StimulationRole = stimulationDevices.state.value.selectedRole) {
        val requiredPermissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        if (requiredPermissions.any {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }) {
            stimulationPermissionRequestPending = role
            ActivityCompat.requestPermissions(this, requiredPermissions, REQUEST_CODE_PERMISSIONS)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4104)
        }
        stimulationPicker?.close()
        stimulationPicker = Sj01DevicePicker(this, role, stimulationDevices).also { it.show() }
    }

    // --- 采集与传输控制 ---

    fun ctrlECGCollect(turnOn: Boolean) {
        if (turnOn) {
            try {
                deviceViewModel.resetWristbandCollectionStatistics()
                val files = wristbandRecorder.start()
                AcquisitionRegistry.ecgSession = files.sessionId
                AcquisitionRegistry.ecgDirectory = files.ecgFile.parent
                AcquisitionRegistry.ecgRecording = false
                AcquisitionRegistry.lastEcgFrameAt = 0
                if (wristbandClient.startCollection()) {
                    AcquisitionRegistry.ecgRecording = true
                    wristbandRecorder.writeEvent("COLLECTION_START", "WRISTBAND", "COMMAND_SUBMITTED", "")
                    deviceViewModel.setWristbandRecordingStatus("正在保存：${files.sessionId}")
                    Toast.makeText(this, "开始采集并记录 CSV", Toast.LENGTH_SHORT).show()
                } else {
                    wristbandRecorder.stop("COMMAND_REJECTED")
                }
            } catch (error: Exception) {
                deviceViewModel.setWristbandRecordingStatus("创建 CSV 失败：${error.message}")
                Toast.makeText(this, "创建采集文件失败", Toast.LENGTH_SHORT).show()
            }
        } else {
            AcquisitionRegistry.ecgRecording = false
            val commandSubmitted = wristbandClient.stopCollection()
            deviceViewModel.resetWristbandCollectionStatistics()
            val files = wristbandRecorder.stop(if (commandSubmitted) "COMMAND_SUBMITTED" else "COMMAND_REJECTED")
            if (files != null) {
                deviceViewModel.setWristbandRecordingStatus("正在导出 CSV...")
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val exportedPath = wristbandCsvExporter.export(files)
                        deviceViewModel.setWristbandRecordingStatus("已导出：$exportedPath")
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, "CSV 已导出到下载/${getString(R.string.export_folder)}", Toast.LENGTH_SHORT).show()
                        }
                    } catch (error: Exception) {
                        deviceViewModel.setWristbandRecordingStatus("导出失败，原件已保存：${files.ecgFile.parent}")
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, "CSV 导出失败：${error.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            Toast.makeText(this, "停止采集并保存 CSV", Toast.LENGTH_SHORT).show()
        }

    }

    fun ctrlCatEyeCollect(turnOn: Boolean) {
        CatEyeAcquisitionService.command(this,
            if (turnOn) CatEyeAcquisitionService.START else CatEyeAcquisitionService.STOP)
    }

    fun ctrlECGTransfer(turnOn: Boolean) {
        // 发送传输指令
        bleClient.sendControlCommand(ByteUtil.packTransferCommand(turnOn))
        if (turnOn){
            //bleClient.startBlePerformanceTest()
            Toast.makeText(this, "开始传输", Toast.LENGTH_SHORT).show()
        } else {
            //bleClient.stopBlePerformanceTest()
            Toast.makeText(this, "停止传输", Toast.LENGTH_SHORT).show()
        }

    }

    // --- 权限管理 ---
    fun checkAndRequestPermissions() {
        val requiredPermissions = arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
        )

        val allPermissionsGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (!allPermissionsGranted) {
            ActivityCompat.requestPermissions(this, requiredPermissions, REQUEST_CODE_PERMISSIONS)
        } else {
            onAllPermissionsGranted()
        }
    }

    override fun onRequestPermissionsResult(
            requestCode: Int,
            permissions: Array<String>,
    grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            val allPermissionsGranted = grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allPermissionsGranted) {
                if (wristbandPermissionRequestPending) {
                    wristbandPermissionRequestPending = false
                    connectWristbandDevice()
                } else if (catEyePermissionRequestPending) {
                    catEyePermissionRequestPending = false
                    connectCatEyeDevice()
                } else if (stimulationPermissionRequestPending != null) {
                    val role = stimulationPermissionRequestPending!!
                    stimulationPermissionRequestPending = null
                    connectVNSDevice(role)
                } else onAllPermissionsGranted()
            } else {
                wristbandPermissionRequestPending = false
                catEyePermissionRequestPending = false
                stimulationPermissionRequestPending = null
                onPermissionsDenied()
            }
        }
    }

    private fun onAllPermissionsGranted() {
        val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        if (bluetoothAdapter != null && bluetoothAdapter.isEnabled) {
            bleClient.startScan()
            connectVNSDevice()
        } else {
            bleClient.ensureBluetoothEnabled()
        }
    }

    private fun onPermissionsDenied() {
        // 处理权限被拒绝的情况
        Toast.makeText(this, "必须授予蓝牙权限才能使用此功能", Toast.LENGTH_SHORT).show()
    }

    override fun onBleScanResult(device: BluetoothDevice, rssi: Int) {
        runOnUiThread {
            ecgDevice = device
            deviceViewModel.setDevice1Online(true)
        }
    }

    override fun onBleScanFinished() {
        // 扫描结束回调，无需额外处理（BottomSheet 中已有状态提示）
    }
    override fun onBleConnected(gatt: BluetoothGatt?) {
        //Log.i(TAG, "onConnected: ")
        runOnUiThread {
            deviceViewModel.setDevice1Connected(true)
        }
    }

    override fun onBleDisconnected(gatt: BluetoothGatt?) {
        runOnUiThread {
            deviceViewModel.setDevice1Connected(false)
        }
    }

    override fun onDataReceived(data: ByteArray) {
        // 注意：原 Java 代码这里写的是 deviceViewModel.pushRawBluetoothData(bytes);
        // 但参数名是 data，这里修正为 data
        mainViewModel.pushRawBluetoothData(data)
    }

    override fun onWristbandFound(device: BluetoothDevice, rssi: Int) {
        deviceViewModel.setDevice1Online(true)
    }

    override fun onWristbandStateChanged(state: String, connected: Boolean) {
        if (!connected) AcquisitionRegistry.ecgRecording = false
        deviceViewModel.setWristbandStatus(state)
        deviceViewModel.setDevice1Connected(connected)
    }

    override fun onWristbandReady(device: BluetoothDevice) {
        deviceViewModel.setDevice1Name("${device.name ?: "腕带"} · ${device.address}")
        deviceViewModel.setWristbandStatus("腕带已就绪：${device.name ?: device.address}")
    }

    override fun onWristbandData(data: ByteArray, packetCount: Long, byteCount: Long) {
        deviceViewModel.setWristbandStatistics(packetCount, byteCount)
        val preview = data.take(24).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
        deviceViewModel.setWristbandLatestHex(if (data.size > 24) "$preview …" else preview)
    }

    override fun onWristbandEcgStatistics(
        validFrames: Long,
        checksumErrors: Long,
        lostFrames: Long,
        latestMv: Double
    ) {
        deviceViewModel.setWristbandEcgStatistics(validFrames, checksumErrors, lostFrames, latestMv)
    }

    override fun onWristbandEcgFrame(frame: WristbandEcgFrame, receivedTimeMs: Long) {
        AcquisitionRegistry.lastEcgFrameAt = android.os.SystemClock.elapsedRealtime()
        mainViewModel.pushWristbandWaveform(frame.millivoltSamples)
        try {
            wristbandRecorder.appendFrame(frame, receivedTimeMs)
        } catch (error: Exception) {
            deviceViewModel.setWristbandRecordingStatus("写入 CSV 失败：${error.message}")
        }
    }

    override fun onWristbandError(message: String) {
        deviceViewModel.setWristbandStatus(message)
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onCatEyeFound(device: BluetoothDevice, rssi: Int) {
        deviceViewModel.setCatEyeStatus("发现猫眼：${device.name ?: device.address}，RSSI $rssi")
    }

    override fun onCatEyeStateChanged(state: String, ready: Boolean) {
        deviceViewModel.setCatEyeStatus(state)
        deviceViewModel.setCatEyeReady(ready)
    }

    override fun onCatEyeReady(device: BluetoothDevice) {
        deviceViewModel.setCatEyeStatus("猫眼已就绪：${device.name ?: device.address}")
    }

    override fun onCatEyeData(data: ByteArray, packetCount: Long, byteCount: Long) {
        deviceViewModel.setCatEyeStatistics(packetCount, byteCount)
        val preview = data.take(24).joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
        deviceViewModel.setCatEyeLatestHex(if (data.size > 24) "$preview …" else preview)
    }

    override fun onCatEyeEegStatistics(
        validFrames: Long,
        checksumErrors: Long,
        sampleCount: Long,
        latestRaw: Short?
    ) {
        deviceViewModel.setCatEyeEegStatistics(validFrames, checksumErrors, sampleCount, latestRaw)
    }

    override fun onCatEyeEegFrame(frame: CatEyeEegFrame, receivedTimeMs: Long) {
        // 最小闭环只验证 BLE、拆包和计数；换算系数确认后再接实时 EEG 波形。
    }

    override fun onCatEyeError(message: String) {
        deviceViewModel.setCatEyeStatus(message)
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        AcquisitionRegistry.ecgRecording = false
        stimulationPicker?.close()
        wristbandRecorder.close()
        wristbandClient.close()
        catEyeClient.close()
        super.onDestroy()
    }

}
