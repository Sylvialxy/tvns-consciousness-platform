package com.example.platform.cateye

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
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
import com.example.platform.R
import com.google.android.material.bottomsheet.BottomSheetDialog

@SuppressLint("MissingPermission")
class CatEyeBleClient(
    private val context: Context,
    private val callback: CatEyeCallback,
    private val onSelected: ((BluetoothDevice) -> Unit)? = null
) {
    private val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
    private val handler = Handler(Looper.getMainLooper())
    private val devices = mutableListOf<BluetoothDevice>()
    private val seenAddresses = mutableSetOf<String>()
    private val parser = CatEyeFrameParser()
    private var scanCallback: ScanCallback? = null
    private var scanDialog: BottomSheetDialog? = null
    private var listAdapter: DeviceAdapter? = null
    private var scanProgress: ProgressBar? = null
    private var scanStatus: TextView? = null
    private var gatt: BluetoothGatt? = null
    private var connectedDevice: BluetoothDevice? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var serviceReady = false
    private var collectionActive = false
    private var starting = false
    private val startAfterStop = Runnable {
        if (starting && serviceReady) {
            starting = false
            // Accept notifications immediately; a write callback is not a device-level ACK.
            collectionActive = true
            if (writeCommand(CatEyeProtocol.START_EEG, "开始采集")) {
                callback.onCatEyeStateChanged("等待首帧 EEG", true)
            } else collectionActive = false
        }
    }
    private var packetCount = 0L
    private var byteCount = 0L
    private var validFrames = 0L
    private var checksumErrors = 0L
    private var sampleCount = 0L

    fun isBluetoothEnabled() = adapter?.isEnabled == true

    fun searchDevice() {
        if (!isBluetoothEnabled()) {
            callback.onCatEyeError("请先打开蓝牙")
            return
        }
        stopScan()
        devices.clear()
        seenAddresses.clear()
        showScanDialog()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val name = result.scanRecord?.deviceName ?: device.name
                val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                if (!CatEyeProtocol.isCandidate(name, services) || !seenAddresses.add(device.address)) return
                devices.add(device)
                handler.post { listAdapter?.notifyDataSetChanged() }
                callback.onCatEyeFound(device, result.rssi)
            }

            override fun onScanFailed(errorCode: Int) {
                callback.onCatEyeError("猫眼扫描失败：$errorCode")
                finishScan("扫描失败，请重试")
            }
        }
        adapter?.bluetoothLeScanner?.startScan(null, settings, scanCallback)
        handler.postDelayed(scanTimeout, SCAN_DURATION_MS)
    }

    fun startCollection(): Boolean {
        if (!serviceReady) {
            callback.onCatEyeError("猫眼尚未就绪，无法开始采集")
            return false
        }
        if (collectionActive || starting) return true
        resetStatistics()
        starting = true
        if (!writeCommand(CatEyeProtocol.STOP_EEG, "预停止")) {
            starting = false
            return false
        }
        callback.onCatEyeStateChanged("正在启动 EEG 上传", true)
        if (writeCharacteristic?.writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            handler.postDelayed(startAfterStop, START_AFTER_STOP_DELAY_MS)
        }
        return true
    }

    fun stopCollection(): Boolean {
        starting = false
        handler.removeCallbacks(startAfterStop)
        collectionActive = false
        val submitted = writeCommand(CatEyeProtocol.STOP_EEG, "停止采集")
        if (submitted) callback.onCatEyeStateChanged("猫眼已就绪，采集已停止", true)
        return submitted
    }

    fun close() {
        stopScan()
        scanDialog?.dismiss()
        scanDialog = null
        handler.removeCallbacksAndMessages(null)
        starting = false
        collectionActive = false
        serviceReady = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    fun connect(device: BluetoothDevice) {
        stopScan()
        scanDialog?.dismiss()
        handler.removeCallbacks(startAfterStop)
        starting = false
        gatt?.disconnect()
        gatt?.close()
        connectedDevice = device
        serviceReady = false
        collectionActive = false
        notifyCharacteristic = null
        writeCharacteristic = null
        resetStatistics()
        callback.onCatEyeStateChanged("正在连接 ${device.name ?: device.address}", false)
        Log.i(TAG, "connectGatt: name=${device.name}, address=${device.address}")
        gatt = device.connectGatt(context.applicationContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            Log.i(TAG, "connection state: status=$status, newState=$newState, address=${gatt.device.address}")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                serviceReady = false
                starting = false
                collectionActive = false
                callback.onCatEyeError("猫眼连接失败：GATT $status")
                callback.onCatEyeStateChanged("连接失败", false)
                gatt.close()
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    callback.onCatEyeStateChanged("已连接，正在协商 MTU", false)
                    if (!gatt.requestMtu(REQUESTED_MTU)) gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    starting = false
                    handler.removeCallbacks(startAfterStop)
                    collectionActive = false
                    serviceReady = false
                    notifyCharacteristic = null
                    writeCharacteristic = null
                    callback.onCatEyeStateChanged("猫眼已断开", false)
                    gatt.close()
                    if (this@CatEyeBleClient.gatt === gatt) this@CatEyeBleClient.gatt = null
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            Log.i(TAG, "MTU changed: mtu=$mtu, status=$status")
            callback.onCatEyeStateChanged("MTU $mtu，正在发现服务", false)
            if (!gatt.discoverServices()) callback.onCatEyeError("无法启动猫眼服务发现")
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            Log.i(TAG, "services discovered: status=$status, count=${gatt.services.size}")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                callback.onCatEyeError("猫眼服务发现失败：$status")
                return
            }
            val service = gatt.getService(CatEyeProtocol.SERVICE_UUID)
            val notify = service?.getCharacteristic(CatEyeProtocol.NOTIFY_UUID)
            val write = service?.getCharacteristic(CatEyeProtocol.WRITE_UUID)
            if (notify == null || write == null) {
                callback.onCatEyeError("未找到猫眼 FFF0/FFF1/FFF2，请确认所选设备")
                return
            }
            if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
                write.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0) {
                callback.onCatEyeError("猫眼特征属性不兼容")
                return
            }
            notifyCharacteristic = notify
            writeCharacteristic = write.apply {
                writeType = if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            if (!gatt.setCharacteristicNotification(notify, true)) {
                callback.onCatEyeError("无法开启猫眼数据通知")
                return
            }
            val descriptor = notify.getDescriptor(CatEyeProtocol.CCCD_UUID)
            if (descriptor == null) {
                callback.onCatEyeError("猫眼 FFF1 缺少 CCCD")
                return
            }
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (!gatt.writeDescriptor(descriptor)) callback.onCatEyeError("猫眼通知订阅未能提交")
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            Log.i(TAG, "descriptor write: uuid=${descriptor.uuid}, status=$status")
            if (descriptor.uuid != CatEyeProtocol.CCCD_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                serviceReady = true
                callback.onCatEyeStateChanged("猫眼已就绪", true)
                connectedDevice?.let(callback::onCatEyeReady)
            } else callback.onCatEyeError("猫眼通知订阅失败：$status")
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            handleNotification(characteristic, characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            handleNotification(characteristic, value)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (this@CatEyeBleClient.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                starting = false
                collectionActive = false
                handler.removeCallbacks(startAfterStop)
                callback.onCatEyeError("猫眼命令发送失败：$status")
            } else if (starting && characteristic.writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
                handler.removeCallbacks(startAfterStop)
                handler.postDelayed(startAfterStop, START_AFTER_STOP_DELAY_MS)
            }
        }
    }

    private fun handleNotification(characteristic: BluetoothGattCharacteristic, data: ByteArray) {
        if (characteristic.uuid != CatEyeProtocol.NOTIFY_UUID || !collectionActive) return
        packetCount++
        byteCount += data.size
        callback.onCatEyeData(data.copyOf(), packetCount, byteCount)
        val result = parser.append(data)
        checksumErrors += result.checksumErrors
        for (frame in result.frames) {
            validFrames++
            sampleCount += frame.samples.size
            callback.onCatEyeEegFrame(frame, System.currentTimeMillis())
        }
        callback.onCatEyeEegStatistics(validFrames, checksumErrors, sampleCount, result.frames.lastOrNull()?.samples?.lastOrNull())
    }

    private fun writeCommand(command: ByteArray, label: String): Boolean {
        val currentGatt = gatt
        val characteristic = writeCharacteristic
        if (!serviceReady || currentGatt == null || characteristic == null) {
            callback.onCatEyeError("猫眼尚未就绪，无法$label")
            return false
        }
        characteristic.value = command
        val submitted = currentGatt.writeCharacteristic(characteristic)
        if (!submitted) callback.onCatEyeError("$label 命令未能提交")
        return submitted
    }

    private fun resetStatistics() {
        packetCount = 0
        byteCount = 0
        validFrames = 0
        checksumErrors = 0
        sampleCount = 0
        parser.reset()
    }

    private fun showScanDialog() {
        scanDialog = BottomSheetDialog(context, R.style.BottomSheetDialogTheme)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_bluetooth_scan, null)
        val list = view.findViewById<ListView>(R.id.lv_devices)
        scanProgress = view.findViewById(R.id.progress_scanning)
        scanStatus = view.findViewById<TextView>(R.id.tv_scan_status).apply { text = "正在搜索猫眼..." }
        listAdapter = DeviceAdapter(context, devices)
        list.adapter = listAdapter
        list.setOnItemClickListener { _, _, position, _ ->
            val device = devices[position]
            stopScan()
            scanDialog?.dismiss()
            if (onSelected != null) onSelected.invoke(device) else connect(device)
        }
        view.findViewById<View>(R.id.btn_close).setOnClickListener { scanDialog?.dismiss() }
        scanDialog?.setContentView(view)
        scanDialog?.setOnDismissListener { stopScan() }
        scanDialog?.show()
    }

    private val scanTimeout = Runnable {
        stopScan()
        scanProgress?.visibility = View.INVISIBLE
        scanStatus?.text = if (devices.isEmpty()) "未找到猫眼" else "搜索完成，请选择猫眼"
    }

    private fun finishScan(message: String) {
        stopScan()
        handler.post { scanProgress?.visibility = View.INVISIBLE; scanStatus?.text = message }
    }

    private fun stopScan() {
        handler.removeCallbacks(scanTimeout)
        scanCallback?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
        scanCallback = null
    }

    private class DeviceAdapter(private val context: Context, private val devices: List<BluetoothDevice>) : BaseAdapter() {
        override fun getCount() = devices.size
        override fun getItem(position: Int) = devices[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_bluetooth_device, parent, false)
            val device = devices[position]
            view.findViewById<TextView>(R.id.tv_device_name).text = device.name ?: "未命名猫眼"
            view.findViewById<TextView>(R.id.tv_device_address).text = device.address
            return view
        }
    }

    companion object {
        private const val TAG = "CatEyeBleClient"
        private const val SCAN_DURATION_MS = 10_000L
        private const val START_AFTER_STOP_DELAY_MS = 150L
        private const val REQUESTED_MTU = 247
    }
}
