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
import com.example.platform.bluetooth.BluetoothClient
import com.example.platform.bluetooth.ByteUtil
import com.example.platform.logic.AppMode
import com.example.platform.logic.strategy.InterventionManager
import com.example.platform.tvns.TvnsController
import com.example.platform.viewmodel.DeviceViewModel
import com.example.platform.ui.fragments.*
import com.example.platform.utils.Constants.REQUEST_CODE_PERMISSIONS
import com.example.platform.utils.FormattedTime
import com.example.platform.viewmodel.MainViewModel
import com.google.android.material.appbar.MaterialToolbar
import java.time.LocalDateTime
import java.time.ZoneId


@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity(), BleCallback, BluetoothClient.BluetoothListener {
    // 管理各个页面
    private val deviceFragment = DeviceFragment()
    private val presetFragment = PresetFragment()

    private val naviFragment = NaviFragment()
    private val hrvbFragment = HRVBFragment()
    private val tvnsFragment = TVNSFragment()
    private val baseFragment = BaseFragment()
    private val experimentFragment = ExperimentFragment()

    // 蓝牙通信客户端
    private lateinit var bleClient: BleClient // 低功耗蓝牙客户端
    private lateinit var bluetoothClient: BluetoothClient // 经典蓝牙客户端

    // MVVM 架构
    private lateinit var deviceViewModel: DeviceViewModel
    private lateinit var mainViewModel : MainViewModel

    private var ecgDevice: BluetoothDevice? = null
    private var vnsDevice: BluetoothDevice? = null

    private var currentMode = AppMode.IDLE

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

        initView()
        initToolbar()

        // 蓝牙模块
        bleClient = BleClient(this)
        bleClient.setBleCallback(this)
        bluetoothClient = BluetoothClient.getInstance(this)
        bluetoothClient.setListener(this)

        // 初始化 Controller
        // 将 ViewModel 的连接状态判断通过 Lambda 传进去
        tvnsController = TvnsController(
            bluetoothClient = bluetoothClient,
            isDeviceConnected = {
                deviceViewModel.device2Connected.value == true
            }
        )
        // VM
        deviceViewModel = ViewModelProvider(this)[DeviceViewModel::class.java]
        mainViewModel = ViewModelProvider(this)[MainViewModel::class.java]

        mainViewModel.interventionManager = InterventionManager(tvnsController, scope = lifecycleScope,ecgRepository = mainViewModel.repository)
    }

    private fun initView() {
        loadFragment(naviFragment)
    }

    private fun initToolbar() {
        // 1. 初始化 Toolbar
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        // 2. 设置标题 (XML中已设置，这里是为了保险或动态修改)
        supportActionBar?.title = "自适应反馈的 tVNS 干预系统"

        // 3. 启用返回按钮 (左上角的小箭头)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        // 4. 设置返回按钮点击事件 -> 退出 Activity
        toolbar.setNavigationOnClickListener {
            finish() // 结束当前 Activity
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

    fun showPresetFragment() {
        loadFragment(presetFragment)
    }

    fun onModeChanged(mode: AppMode) {
        currentMode = mode

        // 【修复】：必须通知数据仓库切换模式，开启数据处理大门
        // 既然你在 onCreate 中用到了 mainViewModel.repository，这里直接调用
        mainViewModel.repository.switchMode(mode)

        when (currentMode) {
            AppMode.BASE -> loadFragment(baseFragment)
            AppMode.HRVB -> loadFragment(hrvbFragment)
            AppMode.tVNS -> loadFragment(tvnsFragment)
            AppMode.EXPERIMENT -> loadFragment(experimentFragment)
            AppMode.IDLE -> {
                mainViewModel.repository.switchMode(AppMode.IDLE) // 确保退回空闲
            }
        }
    }

    // --- 蓝牙连接逻辑 ---

    fun connectECGDevice() {
        // 弹出扫描列表供用户选择目标心电设备
        bleClient.searchDevice()
    }

    fun connectVNSDevice() {
        // scan devices and match device name.
        vnsDevice?.let {
            // 实现连接逻辑
            // 扫描-点击-连接
        }
    }

    // --- 采集与传输控制 ---

    fun ctrlECGCollect(turnOn: Boolean) {
        // 发送采集指令
        val timeParam = if (turnOn) getFormattedDateTime() else null
        bleClient.sendControlCommand(ByteUtil.packCollectCommand(turnOn, timeParam))
        if (turnOn)
            Toast.makeText(this, "开始采集", Toast.LENGTH_SHORT).show()
        else
            Toast.makeText(this, "停止采集", Toast.LENGTH_SHORT).show()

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
                onAllPermissionsGranted()
            } else {
                onPermissionsDenied()
            }
        }
    }

    private fun onAllPermissionsGranted() {
        val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        if (bluetoothAdapter != null && bluetoothAdapter.isEnabled) {
            bleClient.startScan()
            bluetoothClient.searchDevice(this)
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

    override fun onDeviceFound(device: BluetoothDevice?) {
        deviceViewModel.setDevice2Online(true)
    }

    override fun onConnected(isSuccess: Boolean) {
        deviceViewModel.setDevice2Connected(isSuccess)
    }

    override fun onDisconnected() {
        deviceViewModel.setDevice2Connected(false)
    }

}