package com.example.platform.controller

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.fragment.app.DialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlin.math.abs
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
import com.example.platform.wristband.WristbandBleClient
import com.example.platform.wristband.WristbandCallback
import com.example.platform.wristband.WristbandEcgFrame
import com.example.platform.wristband.WristbandSessionRecorder
import com.example.platform.wristband.WristbandCsvExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId


@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity(), BleCallback, BluetoothClient.BluetoothListener, WristbandCallback {
    // 管理各个页面
    private val presetFragment = PresetFragment()

    private val naviFragment = NaviFragment()
    private val hrvbFragment = HRVBFragment()
    private val tvnsFragment = TVNSFragment()
    private val baseFragment = BaseFragment()
    private val experimentFragment = ExperimentFragment()
    private val treatmentRecordsFragment = TreatmentRecordsFragment()

    // 蓝牙通信客户端
    private lateinit var bleClient: BleClient // 低功耗蓝牙客户端
    private lateinit var bluetoothClient: BluetoothClient // SJ01 BLE 客户端
    private lateinit var wristbandClient: WristbandBleClient
    private lateinit var wristbandRecorder: WristbandSessionRecorder
    private lateinit var wristbandCsvExporter: WristbandCsvExporter

    // MVVM 架构
    private lateinit var deviceViewModel: DeviceViewModel
    private lateinit var mainViewModel : MainViewModel

    private var ecgDevice: BluetoothDevice? = null
    private var vnsDevice: BluetoothDevice? = null

    private var currentMode = AppMode.IDLE
    private var wristbandPermissionRequestPending = false
    @Volatile private var triggerLastFrame: WristbandEcgFrame? = null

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
        com.example.platform.logic.heartrate.MetricTimingSettings.load(this)
        setContentView(R.layout.activity_main)
        // 保持屏幕常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (savedInstanceState == null) {
            initView()
        }
        initToolbar()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { requestPageExit() }
        })

        // 蓝牙模块
        bleClient = BleClient(this)
        bleClient.setBleCallback(this)
        bluetoothClient = BluetoothClient.getInstance(this)
        bluetoothClient.setListener(this)
        wristbandClient = WristbandBleClient(this, this)
        wristbandRecorder = WristbandSessionRecorder(this)
        wristbandCsvExporter = WristbandCsvExporter(this)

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
        initDeviceFloatingEntry()

        mainViewModel.interventionManager = InterventionManager(tvnsController, scope = lifecycleScope,ecgRepository = mainViewModel.repository)
        lifecycleScope.launch {
            tvnsController.message.collect { message ->
                android.util.Log.i("SJ01", message)
                if (message.contains("失败")) Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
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
        supportActionBar?.title = "自适应反馈的 tVNS 干预系统"

        fun updateNavigationIcon() {
            supportActionBar?.setDisplayHomeAsUpEnabled(
                supportFragmentManager.backStackEntryCount > 0
            )
        }
        supportFragmentManager.addOnBackStackChangedListener { updateNavigationIcon() }
        updateNavigationIcon()

        toolbar.setNavigationOnClickListener {
            requestPageExit()
        }
    }

    private fun requestPageExit() {
        val current = supportFragmentManager.findFragmentById(R.id.fragment_container)
        val leave = {
            if (!supportFragmentManager.isStateSaved) {
                if (supportFragmentManager.backStackEntryCount > 0) supportFragmentManager.popBackStack()
                else finish()
            }
        }
        if (current is HeartRateLoopFragment) current.requestExitAfterStop(leave) else leave()
    }

    // --- Fragment 管理 ---

    private fun loadFragment(fragment: Fragment) {
        if(supportFragmentManager.isStateSaved) return
        val started=android.os.SystemClock.uptimeMillis()
        val callbacks=object:androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewCreated(fm:androidx.fragment.app.FragmentManager,f:androidx.fragment.app.Fragment,v:View,state:Bundle?) {
                if(f!==fragment)return
                fm.unregisterFragmentLifecycleCallbacks(this)
                v.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw():Boolean {
                        if(v.viewTreeObserver.isAlive)v.viewTreeObserver.removeOnPreDrawListener(this)
                        android.util.Log.i("PageNavigation","${f.javaClass.simpleName} first_draw_ms=${android.os.SystemClock.uptimeMillis()-started}")
                        return true
                    }
                })
            }
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(callbacks,false)
        supportFragmentManager
                .beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.fragment_container, fragment)
                .addToBackStack(null)
                .commit()
    }

    fun showDeviceFragment(selectedTab:Int?=null) {
        // A separate window leaves the experiment view, lifecycle and repository mode intact.
        if (supportFragmentManager.isStateSaved) return
        val existing=supportFragmentManager.findFragmentByTag("device_management_overlay") as? DeviceManagementDialog
        if(existing!=null) { selectedTab?.let { existing.selectTab(it) };return }
        DeviceManagementDialog().apply {
            arguments=Bundle().apply { putInt("tab",selectedTab ?: getSharedPreferences("device_floating_entry",MODE_PRIVATE).getInt("tab",0)) }
        }.showNow(supportFragmentManager, "device_management_overlay")
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initDeviceFloatingEntry() {
        val button = findViewById<MaterialButton>(R.id.device_floating_entry)
        val bounds = findViewById<View>(R.id.device_floating_bounds)
        val preferences = getSharedPreferences("device_floating_entry", MODE_PRIVATE)
        val migrated=preferences.getBoolean("labelled_position",false)
        var fractionX = if(migrated)preferences.getFloat("x",1f).coerceIn(0f,1f) else 1f
        // Start below the toolbar, away from the lower experiment stop controls.
        // Explicitly dragged positions remain unchanged across launches.
        var fractionY = if(migrated)preferences.getFloat("y",0f).coerceIn(0f,1f) else 0f
        if(!migrated)preferences.edit().putBoolean("labelled_position",true).putFloat("x",1f).putFloat("y",0f).apply()
        val padding = 12 * resources.displayMetrics.density
        fun maxX() = (bounds.width - button.width - padding).coerceAtLeast(padding)
        fun maxY() = (bounds.height - button.height - padding - 96*resources.displayMetrics.density).coerceAtLeast(padding)
        fun placeButton() {
            button.x = padding + fractionX * (maxX() - padding)
            button.y = padding + fractionY * (maxY() - padding)
            if(supportFragmentManager.findFragmentById(R.id.fragment_container) is NaviFragment && fractionY==0f) {
                button.y=40*resources.displayMetrics.density
                if(fractionX==1f)button.x=(bounds.width-button.width-36*resources.displayMetrics.density).coerceAtLeast(padding)
            }
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(object:androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentResumed(fm:androidx.fragment.app.FragmentManager,f:androidx.fragment.app.Fragment) { button.post { placeButton() } }
        },false)
        bounds.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            placeButton()
        }
        button.post { placeButton() }
        button.setOnClickListener { showDeviceFragment() }
        fun updateConnectionIndicator() {
            val wristbandConnected = deviceViewModel.device1Connected.value == true
            val stimulatorConnected = deviceViewModel.device2Connected.value == true
            val connectedCount = (if (wristbandConnected) 1 else 0) +
                (if (stimulatorConnected) 1 else 0)
            // Connection indication only: it neither changes mode nor implies collection/readiness.
            val color = when (connectedCount) {
                2 -> "#0F766E"
                1 -> "#B45309"
                else -> "#475569"
            }
            button.backgroundTintList = android.content.res.ColorStateList.valueOf(
                android.graphics.Color.parseColor(color))
            button.text="设备 · $connectedCount/2"
            val status = "设备连接 $connectedCount/2，腕带${if (wristbandConnected) "已连接" else "未连接"}，" +
                "刺激器${if (stimulatorConnected) "已连接" else "未连接"}"
            button.contentDescription = "设备管理，$status，按住可拖动"
            androidx.appcompat.widget.TooltipCompat.setTooltipText(button, status)
        }
        deviceViewModel.device1Connected.observe(this) { updateConnectionIndicator() }
        deviceViewModel.device2Connected.observe(this) { updateConnectionIndicator() }
        updateConnectionIndicator()
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = button.x
                    startY = button.y
                    dragging = false
                    button.isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        button.isPressed = false
                        button.x = (startX + dx).coerceIn(padding, maxX())
                        button.y = (startY + dy).coerceIn(padding, maxY())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    button.isPressed = false
                    if (dragging) {
                        fractionX = if(button.x+button.width/2f < bounds.width/2f)0f else 1f
                        fractionY = if (maxY() > padding) (button.y - padding) / (maxY() - padding) else 0f
                        preferences.edit().putFloat("x", fractionX).putFloat("y", fractionY).apply()
                        placeButton()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        button.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun showTrendSetup() {
        loadFragment(com.example.platform.ui.fragments.PresetFragment().apply { arguments=android.os.Bundle().apply { putBoolean("trendEntry",true) } })
    }

    fun showPresetFragment() {
        loadFragment(presetFragment)
    }

    fun showExperimentSelection() {
        loadFragment(com.example.platform.ui.fragments.ExperimentSelectionFragment())
    }

    fun showTreatmentRecordsFragment() {
        loadFragment(treatmentRecordsFragment)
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
            AppMode.HEART_RATE_TRIGGER -> loadFragment(com.example.platform.ui.fragments.HeartRateLoopFragment())
            AppMode.IDLE -> {
                mainViewModel.repository.switchMode(AppMode.IDLE) // 确保退回空闲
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
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION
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
        val locationManager=getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        if(!locationManager.isLocationEnabled) {
            android.app.AlertDialog.Builder(this).setTitle("请开启定位开关")
                .setMessage("完整蓝牙扫描需要位置权限和定位开关。App不读取GPS位置，此权限用于避免腕表广播被系统过滤。")
                .setNegativeButton("取消",null)
                .setPositiveButton("去设置") { _,_ -> startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .show().apply {
                    getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(android.graphics.Color.parseColor("#1D4ED8"))
                    getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setTextColor(android.graphics.Color.parseColor("#475569"))
                }
            return
        }
        wristbandClient.searchDevice()
    }

    fun ensureExperimentCollection(): Boolean {
        if (!wristbandClient.isReadyForCollection()) {
            Toast.makeText(this, if(wristbandClient.hasConnection()) "腕表正在连接或配置服务，请等待就绪" else "腕表尚未连接，请在设备管理中连接采集腕表", Toast.LENGTH_LONG).show()
            return false
        }
        deviceViewModel.setDevice1Connected(true)
        if (!wristbandClient.isCollecting()) ctrlECGCollect(true)
        return wristbandClient.isCollecting()
    }

    private var closedLoopRecording = false

    fun beginClosedLoopRecording() {
        check(wristbandClient.isReadyForCollection()) { "腕表尚未就绪，请先连接腕表" }
        wristbandRecorder.stop("SESSION_ROTATED")
        val files = wristbandRecorder.start()
        closedLoopRecording = true
        if(!wristbandClient.isCollecting() && !wristbandClient.startCollection()) { endClosedLoopRecording("START_FAILED");error("腕表采集未启动") }
        deviceViewModel.setDevice1Connected(true)
        wristbandRecorder.writeEvent("COLLECTION_START", "WRISTBAND", "COMMAND_SUBMITTED", "source=closed_loop;source_rate=250")
        deviceViewModel.setWristbandRecordingStatus("闭环记录：${files.sessionId}")
        wristbandRecorder.writeEvent("STIM_CONNECTION", "STIMULATOR", "CONNECTED_SNAPSHOT", "connected=${deviceViewModel.device2Connected.value == true};state=${tvnsController.status.value};physical_output_verified=false")
    }

    fun recordClosedLoopEvent(type: String, result: String, details: String) {
        if(closedLoopRecording) wristbandRecorder.writeEvent(type, "CLOSED_LOOP", result, details)
    }

    fun endClosedLoopRecording(result: String) {
        if(!closedLoopRecording) return
        closedLoopRecording = false
        val files = wristbandRecorder.stop(result)
        deviceViewModel.setWristbandRecordingStatus("闭环记录已保存：${files?.sessionId.orEmpty()}")
    }

    fun connectVNSDevice() {
        if (bluetoothClient.isReady) {
            showDeviceFragment(1)
            return
        }
        bluetoothClient.searchDevice(this)
    }

    // --- 采集与传输控制 ---

    fun isWristbandReady():Boolean = wristbandClient.isReadyForCollection()
    @Volatile var lastWristbandFrameAtMs=0L
        private set
    fun isWristbandCollecting(): Boolean = wristbandClient.isCollecting()

    fun disconnectWristband() {
        if (wristbandClient.isCollecting()) ctrlECGCollect(false)
        wristbandClient.disconnect()
    }

    suspend fun disconnectStimulatorConfirmed() {
        tvnsController.stopAndConfirmManual()
        bluetoothClient.close()
        tvnsController.disconnected()
        onDisconnected()
    }

    fun ctrlECGCollect(turnOn: Boolean) {
        if (turnOn) {
            try {
                deviceViewModel.resetWristbandCollectionStatistics()
                mainViewModel.repository.clearData()
                val files = wristbandRecorder.start()
                if (wristbandClient.startCollection()) {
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
                            Toast.makeText(this@MainActivity, "CSV 已导出到下载/tVNS", Toast.LENGTH_SHORT).show()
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
                Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION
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
                } else onAllPermissionsGranted()
            } else {
                wristbandPermissionRequestPending = false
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
        wristbandRecorder.writeEvent("STIM_CONNECTION", "STIMULATOR", if(isSuccess) "CONNECTED" else "FAILED", "connected=$isSuccess")
        deviceViewModel.setDevice2Connected(isSuccess)
        if (isSuccess) {
            tvnsController.refresh()
            showDeviceFragment(1)
        } else {
            tvnsController.disconnected()
        }
    }

    override fun onDisconnected() {
        wristbandRecorder.writeEvent("STIM_CONNECTION", "STIMULATOR", "DISCONNECTED", "connected=false")
        tvnsController.disconnected()
        deviceViewModel.setDevice2Connected(false)
    }

    override fun onWristbandFound(device: BluetoothDevice, rssi: Int) {
        deviceViewModel.setDevice1Online(true)
    }

    override fun onWristbandStateChanged(state: String, connected: Boolean) {
        runCatching { wristbandRecorder.writeEvent("WRISTBAND_STATE", "WRISTBAND", if (connected) "CONNECTED" else "DISCONNECTED", state) }
        if (!connected) triggerLastFrame = null
        deviceViewModel.setWristbandStatus(state)
        deviceViewModel.setDevice1Connected(connected)
    }

    override fun onWristbandReady(device: BluetoothDevice) {
        deviceViewModel.setDevice1Connected(true)
        deviceViewModel.setDevice1Name(device.name ?: device.address)
        deviceViewModel.setWristbandStatus("腕带已就绪：${device.name ?: device.address}")
    }

    override fun onWristbandData(data: ByteArray, packetCount: Long, byteCount: Long) {
        try { wristbandRecorder.appendNotification(data) }
        catch (error: Exception) { deviceViewModel.setWristbandRecordingStatus("原始蓝牙记录失败：${error.message}") }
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
        lastWristbandFrameAtMs=android.os.SystemClock.elapsedRealtime()
        val previous = triggerLastFrame
        // Ignore exact retransmissions for analysis only. Never refresh the watchdog with duplicates.
        if (previous == null || previous.sequence != frame.sequence || !previous.rawSamples.contentEquals(frame.rawSamples)) {
            val continuous = previous == null || frame.sequence == (previous.sequence + 1) % 256
            triggerLastFrame = frame
            mainViewModel.pushWristbandWaveform(frame.millivoltSamples, continuous)
        }
        try {
            wristbandRecorder.appendFrame(frame, receivedTimeMs)
        } catch (error: Exception) {
            deviceViewModel.setWristbandRecordingStatus("写入 CSV 失败：${error.message}")
        }
    }

    override fun onWristbandError(message: String) {
        runCatching { wristbandRecorder.writeEvent("WRISTBAND_ERROR", "WRISTBAND", "FAILED", message) }
        deviceViewModel.setWristbandStatus(message)
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        tvnsController.destroy()
        bluetoothClient.close()
        wristbandRecorder.close()
        wristbandClient.close()
        super.onDestroy()
    }

}


/** Hosts the existing device controls without replacing or pausing the experiment fragment. */
class DeviceManagementDialog : DialogFragment() {
    private var content:com.example.platform.ui.widgets.UnifiedDeviceContent?=null
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        return com.example.platform.ui.widgets.UnifiedDeviceContent(requireActivity() as MainActivity,
            savedInstanceState?.getInt("tab") ?: arguments?.getInt("tab") ?: 0) { dismiss() }
            .also { content=it }.view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        childFragmentManager.fragments.forEach { childFragmentManager.beginTransaction().remove(it).commitNow() }
    }

    fun selectTab(index:Int) { arguments?.putInt("tab",index);content?.selectTab(index) }
    override fun onSaveInstanceState(outState:Bundle) {
        outState.putInt("tab",content?.selectedTab ?: arguments?.getInt("tab") ?: 0)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroyView() { content?.dispose();content=null;super.onDestroyView() }

    override fun onStart() {
        super.onStart()
        val metrics = resources.displayMetrics
        dialog?.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            setColor(android.graphics.Color.parseColor("#F8FAFC"));cornerRadius=18*metrics.density
        })
        dialog?.window?.setLayout((metrics.widthPixels * 0.94f).toInt().coerceAtMost((620*metrics.density).toInt()),
            (metrics.heightPixels * 0.88f).toInt().coerceAtMost((600*metrics.density).toInt()))
        // The embedded page's legacy return action pops a back stack. In this host it closes only
        // the dialog; it must never pop the activity's experiment session.
        childFragmentManager.findFragmentById(R.id.fragment_container)?.view
            ?.findViewById<View>(R.id.btn_return)?.setOnClickListener { dismiss() }
    }
}
