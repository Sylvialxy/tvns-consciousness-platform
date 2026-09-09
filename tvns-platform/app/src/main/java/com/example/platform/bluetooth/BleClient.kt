package com.example.platform.bluetooth

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.ecg.EcgConfig
import com.google.android.material.bottomsheet.BottomSheetDialog

import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
class BleClient(private val context: Context) {
    private val tag : String? = this::class.simpleName
    private val mainActivity: MainActivity = context as MainActivity
    // 低功耗蓝牙 API 的基础组件
    var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var scanCallback: ScanCallback? = null

    private lateinit var mGatt : BluetoothGatt
    private lateinit var firService : BluetoothGattService
    private lateinit var secService : BluetoothGattService
    private lateinit var ctrlCharacteristic : BluetoothGattCharacteristic
    private lateinit var infoCharacteristic : BluetoothGattCharacteristic
    private lateinit var dataCharacteristic : BluetoothGattCharacteristic

    private var scannedDevices = mutableSetOf<BluetoothDevice>()

    // --- 扫描列表相关 ---
    private val ecgDeviceList = mutableListOf<BluetoothDevice>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var searchDialog: BottomSheetDialog? = null
    private var deviceAdapter: BleDeviceListAdapter? = null
    private var progressBar: ProgressBar? = null
    private var tvStatus: TextView? = null

    private var bleCallback: BleCallback? = null

    private val SCAN_DURATION : Long = 10 * 1000L

    // =========================================================================
    // === 新增：用于长时性能测试的变量 ===
    // =========================================================================
    @Volatile private var isPerformanceTesting = false
    private var testStartTime: Long = 0L
    private val totalPacketsReceived = AtomicInteger(0)
    private val totalBytesReceived = AtomicInteger(0)

    // 假设心电贴片的采样发包率为 200Hz，请根据您的实际硬件配置修改此处
    private val EXPECTED_PACKETS_PER_SEC = 200.0

    init {
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
    }

    // =========================================================================
    // === 新增：供外部调用的测试启停接口 ===
    // =========================================================================
    fun startBlePerformanceTest() {
        if (bluetoothGatt == null) {
            Log.e("BLE_TEST", "蓝牙未连接，无法开始测试！")
            return
        }
        testStartTime = System.currentTimeMillis()
        totalPacketsReceived.set(0)
        totalBytesReceived.set(0)
        isPerformanceTesting = true
        Log.i("BLE_TEST", "=== 🚀 开始长时 BLE 接收性能测试 (目标频率: ${EXPECTED_PACKETS_PER_SEC}Hz) ===")
    }

    fun stopBlePerformanceTest() {
        if (!isPerformanceTesting) return
        isPerformanceTesting = false
        val totalTimeSec = (System.currentTimeMillis() - testStartTime) / 1000.0
        val finalPackets = totalPacketsReceived.get()
        val expectedPackets = totalTimeSec * EXPECTED_PACKETS_PER_SEC
        val finalRate = if (expectedPackets > 0) (finalPackets / expectedPackets) * 100.0 else 0.0

        Log.i("BLE_TEST", "=== 🛑 蓝牙接收性能测试结束 ===")
        Log.i("BLE_TEST", "总耗时: $totalTimeSec 秒 (${String.format("%.2f", totalTimeSec / 60.0)} 分钟)")
        Log.i("BLE_TEST", "理论应收: ${expectedPackets.toInt()} 包")
        Log.i("BLE_TEST", "实际接收: $finalPackets 包")
        Log.i("BLE_TEST", "吞吐总量: ${totalBytesReceived.get()} Bytes")
        Log.i("BLE_TEST", String.format("最终有效接收率: %.2f%%", finalRate))
    }

    private val enableBtLauncher = mainActivity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // User enabled Bluetooth
            Toast.makeText(context,"蓝牙已启用", Toast.LENGTH_LONG).show()
            startScan()
        } else {
            // User did not enable Bluetooth
            Toast.makeText(context,"蓝牙未启用", Toast.LENGTH_LONG).show()
        }
    }

    fun ensureBluetoothEnabled() {
        // Device does not support Bluetooth
        if (bluetoothAdapter == null)
            return
        if (!bluetoothAdapter!!.isEnabled) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBtLauncher.launch(enableBtIntent)
        }
    }

    fun setBleCallback(bleCallback: BleCallback) {
        this.bleCallback = bleCallback
    }

    fun startScan() {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled)
            return
        Log.i(tag, "startScan: ")

        // 清空上次扫描结果
        ecgDeviceList.clear()
        scannedDevices.clear()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()

        val filters = listOf(
            ScanFilter.Builder()
                //.setServiceUuid(ParcelUuid(BleConfig.SERVICE_FIR))
                .build(),
            ScanFilter.Builder()
                //.setServiceUuid(ParcelUuid(BleConfig.SERVICE_SEC))
                .build()
        )

        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                super.onScanResult(callbackType, result)
                if (result.device == null || scannedDevices.contains(result.device))
                    return
                result.device.name?.let {
                    Log.i(tag, "onScanResult: found a device" )
                    scannedDevices.add(result.device)

                    if (it.startsWith(EcgConfig.DEVICE_NAME_PREFIX)) {
                        // 去重添加到 ECG 设备列表
                        if (ecgDeviceList.none { d -> d.address == result.device.address }) {
                            ecgDeviceList.add(result.device)
                            mainHandler.post {
                                deviceAdapter?.notifyDataSetChanged()
                            }
                            bleCallback?.onBleScanResult(result.device, result.rssi)
                        }
                    }
                }
            }
        }

        bluetoothAdapter?.bluetoothLeScanner?.startScan(filters, settings, scanCallback!!)
        // 使用 Timer 安排一个一次性任务，在 SCAN_DURATION 后停止扫描
        Timer().schedule(object : TimerTask() {
            override fun run() {
                stopBleScan()
            }
        }, SCAN_DURATION)
    }

    /**
     * 扫描 BLE 设备并弹出选择列表 (参考 BluetoothClient.searchDevice 的模式)
     * 扫描完成后用户从列表中点击目标心电设备进行连接
     */
    fun searchDevice() {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            Toast.makeText(context, "请先打开蓝牙", Toast.LENGTH_SHORT).show()
            return
        }

        // 清空上次扫描结果
        ecgDeviceList.clear()
        scannedDevices.clear()

        // 显示 BottomSheet 列表
        showBleScanDialog()

        // 开始扫描
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val filters = listOf(
            ScanFilter.Builder().build(),
            ScanFilter.Builder().build()
        )

        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                super.onScanResult(callbackType, result)
                if (result.device == null || scannedDevices.contains(result.device))
                    return
                result.device.name?.let {
                    Log.i(tag, "onScanResult: found a device: $it")
                    scannedDevices.add(result.device)

                    // 仅显示以 DECG 开头的心电设备
                    if (it.startsWith(EcgConfig.DEVICE_NAME_PREFIX)) {
                        if (ecgDeviceList.none { d -> d.address == result.device.address }) {
                            ecgDeviceList.add(result.device)
                            mainHandler.post {
                                deviceAdapter?.notifyDataSetChanged()
                            }
                            bleCallback?.onBleScanResult(result.device, result.rssi)
                        }
                    }
                }
            }
        }

        bluetoothAdapter?.bluetoothLeScanner?.startScan(filters, settings, scanCallback!!)

        // 超时停止扫描
        mainHandler.postDelayed({
            stopBleScan()
            if (progressBar != null) progressBar?.visibility = View.INVISIBLE
            if (tvStatus != null) {
                tvStatus?.text = if (ecgDeviceList.isEmpty()) "未找到心电设备" else "搜索完成，请选择设备"
            }
        }, SCAN_DURATION)
    }

    private fun showBleScanDialog() {
        searchDialog = BottomSheetDialog(context, R.style.BottomSheetDialogTheme)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_bluetooth_scan, null)

        val listView = view.findViewById<ListView>(R.id.lv_devices)
        progressBar = view.findViewById(R.id.progress_scanning)
        tvStatus = view.findViewById(R.id.tv_scan_status)
        tvStatus?.text = "正在搜索心电设备..."
        val btnCancel = view.findViewById<View>(R.id.btn_close)

        deviceAdapter = BleDeviceListAdapter(context, ecgDeviceList)
        listView.adapter = deviceAdapter

        listView.setOnItemClickListener { _, _, position, _ ->
            val device = ecgDeviceList[position]
            stopBleScan()
            searchDialog?.dismiss()
            // 连接选中的设备
            connectToDevice(device)
        }

        btnCancel.setOnClickListener {
            stopBleScan()
            searchDialog?.dismiss()
        }

        searchDialog?.setContentView(view)
        searchDialog?.setOnDismissListener { stopBleScan() }
        searchDialog?.show()
    }

    /**
     * BLE 设备列表适配器
     */
    private class BleDeviceListAdapter(
        private val ctx: Context,
        private val list: List<BluetoothDevice>
    ) : BaseAdapter() {

        override fun getCount() = list.size
        override fun getItem(position: Int) = list[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            var view = convertView
            val holder: ViewHolder
            if (view == null) {
                view = LayoutInflater.from(ctx).inflate(R.layout.item_bluetooth_device, parent, false)
                holder = ViewHolder()
                holder.name = view.findViewById(R.id.tv_device_name)
                holder.address = view.findViewById(R.id.tv_device_address)
                view.tag = holder
            } else {
                holder = view.tag as ViewHolder
            }

            val device = list[position]
            holder.name.text = device.name
            holder.address.text = device.address
            return view!!
        }

        private class ViewHolder {
            lateinit var name: TextView
            lateinit var address: TextView
        }
    }

    fun connectToDevice(device: BluetoothDevice) {
        bluetoothGatt = device.connectGatt(context, false, gattCallback)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothGatt.STATE_CONNECTED -> {
                    bleCallback?.onBleConnected(gatt)
                    gatt.discoverServices()
                    mGatt = gatt
                }
                BluetoothGatt.STATE_DISCONNECTED -> {
                    bleCallback?.onBleDisconnected(gatt)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                initCharacteristic()
            }
            else{
                Log.w(tag, "onServicesDiscovered received: $status")
            }
        }

        /*
        * 莫名其妙的很，那个没有被废弃的三个参数的回调函数并不会触发
        * 目前好像只能用这个方法
        * 有些厂商可以用，有的不行
        * */
        override fun onCharacteristicChanged(gatt: BluetoothGatt,
                                             characteristic: BluetoothGattCharacteristic
        ) {
            super.onCharacteristicChanged(gatt, characteristic)
            val data : ByteArray = characteristic.value
            bleCallback?.onDataReceived(data)


        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            super.onCharacteristicChanged(gatt, characteristic, value)


        }

        // =========================================================================
        // === 新增：统一处理性能统计的核心私有方法 ===
        // =========================================================================
        private fun handleDataReceivedForTest(characteristic: BluetoothGattCharacteristic, data: ByteArray) {
            if (!isPerformanceTesting) return

            // 只有当收到的是数据通道 (dataCharacteristic) 的数据时，才计入心电吞吐量
            // 防止把 info 通道的杂讯算进去
            if (characteristic.uuid == BleConfig.CHARA_DATA) {
                val currentPackets = totalPacketsReceived.incrementAndGet()
                totalBytesReceived.addAndGet(data.size)

                // 每隔 1000 包（大约 25 秒）打印一次实时进度，避免日志阻塞 Binder 线程
                if (currentPackets % 5000 == 0) {
                    val elapsedTimeSec = (System.currentTimeMillis() - testStartTime) / 1000.0
                    val expectedPackets = elapsedTimeSec * EXPECTED_PACKETS_PER_SEC
                    val receiveRate = (currentPackets * 4 / expectedPackets) * 100.0

                    Log.i("BLE_TEST", String.format(
                        "测试中 | 时长: %.1f 秒 | 理论: %.0f 包 | 实际: %d 包 | 接收率: %.2f%%",
                        elapsedTimeSec , expectedPackets, currentPackets * 4, receiveRate
                    ))
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt?,
            descriptor: BluetoothGattDescriptor?,
            status: Int
        ) {
            super.onDescriptorWrite(gatt, descriptor, status)
            Log.i(tag, "onDescriptorWrite: ")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d("BLE", "Descriptor 写入成功" + descriptor?.uuid)
            } else {
                Log.e("BLE", "Descriptor 写入失败" + descriptor?.uuid)
            }
        }

    }

    fun sendControlCommand(command: ByteArray?) {
        ctrlCharacteristic.value = command
        mGatt.writeCharacteristic(ctrlCharacteristic)
        Log.d(tag, "sendControlCommand: ")
    }

    fun initCharacteristic() {
        firService = mGatt.getService(BleConfig.SERVICE_FIR)
        secService = mGatt.getService(BleConfig.SERVICE_SEC)

        // initCharacteristic()
        ctrlCharacteristic = firService.getCharacteristic(BleConfig.CHARA_CTRL)
        // 设置命令可发送
        ctrlCharacteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        infoCharacteristic = firService.getCharacteristic(BleConfig.CHARA_INFO)

        dataCharacteristic = secService.getCharacteristic(BleConfig.CHARA_DATA)

        // 设置数据可接收
        mGatt.setCharacteristicNotification(dataCharacteristic,true)
        mGatt.setCharacteristicNotification(infoCharacteristic,true)

        // initCharacteristic: 00002902-0000-1000-8000-00805f9b34fb
        for (descriptor in dataCharacteristic.descriptors){
            descriptor?.let{
                it.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                Log.i(tag, "initCharacteristic: " + descriptor.uuid)
                if (mGatt.writeDescriptor(descriptor))
                    Log.i(tag, "initCharacteristic: write data descriptor success")
            }
        }

        // 第二个 descriptor 可能写入失败 这块分开写
        for (descriptor in infoCharacteristic.descriptors){
            descriptor?.let{
                it.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                Log.i(tag, "initCharacteristic: " + descriptor.uuid)
                if (mGatt.writeDescriptor(descriptor))
                    Log.i(tag, "initCharacteristic: write info descriptor success")
            }
        }

        // val descriptor = dataCharacteristic.getDescriptor(BleConfig.DEFAULT_CLIENT)
    }

    fun stopBleScan() {
        bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        scannedDevices.clear()
        bleCallback?.onBleScanFinished()
        Log.i(tag, "stopBleScan: ")
    }

    fun disconnect() {
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
    }

    fun close() {
        bluetoothGatt?.let { gatt ->
            gatt.close()
            bluetoothGatt = null
        }
    }

}