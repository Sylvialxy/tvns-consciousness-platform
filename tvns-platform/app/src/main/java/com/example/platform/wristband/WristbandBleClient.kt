package com.example.platform.wristband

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
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.bluetooth.BluetoothAdapter
import androidx.core.content.ContextCompat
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
class WristbandBleClient(
    private val context: Context,
    private val callback: WristbandCallback
) {
    private val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
    private val handler = Handler(Looper.getMainLooper())
    private val devices = mutableListOf<BluetoothDevice>()
    private val seenAddresses = mutableSetOf<String>()
    private val advertisedNames = mutableMapOf<String,String>()
    private var discoveryReceiver: BroadcastReceiver?=null
    private val discoverySources=mutableMapOf<String,String>()
    private var connectionGeneration=0L
    private var retryCount=0
    private var connectionStage="CONNECT"
    private var handshakeTimeout: Runnable?=null

    private var scanCallback: ScanCallback? = null
    private var scanDialog: BottomSheetDialog? = null
    private var listAdapter: DeviceAdapter? = null
    private var scanProgress: ProgressBar? = null
    private var scanStatus: TextView? = null
    private var gatt: BluetoothGatt? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var connectedDevice: BluetoothDevice? = null
    private var packetCount = 0L
    private var byteCount = 0L
    private val ecgParser = WristbandEcgParser()
    private var validEcgFrames = 0L
    private var checksumErrors = 0L
    private var lostEcgFrames = 0L
    private var lastEcgSequence: Int? = null
    @Volatile private var notificationReady = false
    @Volatile private var collectionActive = false
    @Volatile private var serviceDiscoveryStarted = false
    private var serviceDiscoveryAttempts = 0
    private data class Control(val bytes: ByteArray, val label: String, val success: () -> Unit = {})
    private val controls = ArrayDeque<Control>()
    private var pendingControl: Control? = null
    private var controlWritten = false
    private var controlReply = false
    private val replyParser = WristbandReplyParser()
    private var rateAt = 0L
    private var rateFrames = 0L
    @Synchronized private fun resetControls() {
        notificationReady=false
        handler.removeCallbacks(controlTimeout)
        pendingControl = null; controls.clear(); replyParser.reset(); collectionActive = false
    }
    private val controlTimeout = Runnable { synchronized(this) { failControl("命令响应超时，采样模式或采集状态未确认") } }

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true
    fun isCollecting(): Boolean = collectionActive
    fun isReadyForCollection(): Boolean = notificationReady && gatt!=null && writeCharacteristic!=null
    fun hasConnection(): Boolean = gatt!=null

    fun searchDevice() {
        if (!isBluetoothEnabled()) {
            callback.onWristbandError("请先打开蓝牙")
            return
        }
        stopScan()
        connectionGeneration++
        devices.clear()
        advertisedNames.clear()
        discoverySources.clear()
        seenAddresses.clear()
        showScanDialog()

        val builder=ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
        if(adapter?.isLeExtendedAdvertisingSupported==true) {
            builder.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        val settings=builder.build()
        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val name=result.scanRecord?.deviceName?.takeIf { it.isNotBlank() } ?: device.name?.takeIf { it.isNotBlank() }
                handler.post {
                    if(this !== scanCallback) return@post
                    if(name!=null) advertisedNames[device.address]=name
                    discoverySources[device.address]="BLE"
                    // An unnamed first advertisement must not suppress a later scan response.
                    if(seenAddresses.add(device.address)) devices.add(device)
                    devices.sortBy { if(advertisedNames[it.address].equals("heart-sensor-a",true)) 0 else 1 }
                    listAdapter?.notifyDataSetChanged()
                    callback.onWristbandFound(device,result.rssi)
                }
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES,it) }
            }

            override fun onScanFailed(errorCode: Int) {
                callback.onWristbandError("腕带扫描失败：$errorCode")
                finishScan("扫描失败，请重试")
            }
        }
        adapter?.bluetoothLeScanner?.startScan(null, settings, scanCallback)
        handler.postDelayed(scanTimeout, SCAN_DURATION_MS)
    }

    @Synchronized fun startCollection(): Boolean {
        if (collectionActive) return true
        if (gatt == null || writeCharacteristic == null) return false
        resetCollectionStatistics()
        collectionActive = true
        val submitted = enqueueControl(Control(WristbandProtocol.DISABLE_DOWNSAMPLING, "关闭设备降采样（0x06）") {
            callback.onWristbandStateChanged("设备已确认关闭降采样；实际速率待数据验证", true)
        })
        if (submitted) enqueueControl(Control(WristbandProtocol.START_COLLECTION, "开始采集") {
            callback.onWristbandStateChanged("设备已确认开始采集（请求高采样模式）", true)
        })
        if (!submitted) collectionActive = false
        return submitted
    }

    @Synchronized fun stopCollection(): Boolean {
        controls.clear()
        val submitted = enqueueControl(Control(WristbandProtocol.STOP_COLLECTION, "停止采集"))
        collectionActive = false
        resetCollectionStatistics()
        return submitted
    }

    fun disconnect() {
        connectionGeneration++
        handshakeTimeout?.let(handler::removeCallbacks)
        stopScan()
        gatt?.disconnect()
    }

    fun close() {
        connectionGeneration++
        handshakeTimeout?.let(handler::removeCallbacks)
        resetControls()
        stopScan()
        gatt?.close()
        gatt = null
        connectedDevice = null
    }

    private fun connect(device: BluetoothDevice, retry: Boolean = false) {
        if(!WristbandDiscoveryPolicy.supportsGatt(device.type)) {
            callback.onWristbandError("heart-sensor-a被系统识别为仅经典蓝牙设备，当前腕表接口需要BLE GATT。请核对腕表BLE模式或提供经典蓝牙通信协议。")
            return
        }
        if(!retry) { connectionGeneration++;retryCount=0 }
        val epoch=connectionGeneration
        connectionStage="CONNECT"
        stopScan()
        scanDialog?.dismiss()
        closeGattOnly()
        connectedDevice = device
        collectionActive = false
        resetCollectionStatistics()
        serviceDiscoveryStarted = false
        serviceDiscoveryAttempts = 0
        callback.onWristbandStateChanged("正在连接 ${device.name ?: device.address}", false)
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        val activeGatt=gatt
        handshakeTimeout=Runnable {
            if(epoch==connectionGeneration && gatt===activeGatt && !notificationReady) {
                closeGattOnly()
                callback.onWristbandStateChanged("连接超时：$connectionStage",false)
                callback.onWristbandError("连接超时（$connectionStage），请断开其他App后重启heart-sensor-a")
            }
        }.also { handler.postDelayed(it,30000) }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if(gatt !== this@WristbandBleClient.gatt) { gatt.close();return }
            Log.i(TAG, "connection state: status=$status, newState=$newState")
            if(status==19 && WristbandConnectionPolicy.retryHandshake(status,retryCount,notificationReady,collectionActive)) {
                val device=connectedDevice
                val epoch=connectionGeneration
                retryCount++
                closeGattOnly()
                callback.onWristbandStateChanged("GATT19：设备在${connectionStage}阶段断开，重试$retryCount/2",false)
                if(device!=null) handler.postDelayed({ if(epoch==connectionGeneration) connect(device,true) },1500L*retryCount)
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val failedStage=connectionStage
                closeGattOnly()
                callback.onWristbandError("腕表连接失败 GATT $status（$failedStage）；如为19，表示设备端断开。请关闭其他连接并重启heart-sensor-a")
                callback.onWristbandStateChanged("连接失败", false)
                gatt.close()
                if (this@WristbandBleClient.gatt === gatt) this@WristbandBleClient.gatt = null
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if(retryCount>0) { discoverServicesOnce(gatt);return }
                    connectionStage="MTU"
                    callback.onWristbandStateChanged("已连接，正在配置 MTU", false)
                    val mtuRequested = gatt.requestMtu(WristbandProtocol.REQUESTED_MTU)
                    Log.i(TAG, "requestMtu(${WristbandProtocol.REQUESTED_MTU}) submitted=$mtuRequested")
                    if (!mtuRequested) discoverServicesOnce(gatt)
                    else handler.postDelayed({
                        Log.i(TAG, "MTU callback timeout, continuing service discovery")
                        discoverServicesOnce(gatt)
                    }, MTU_CALLBACK_TIMEOUT_MS)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    resetControls()
                    callback.onWristbandStateChanged("已断开", false)
                    notifyCharacteristic = null
                    writeCharacteristic = null
                    gatt.close()
                    if (this@WristbandBleClient.gatt === gatt) this@WristbandBleClient.gatt = null
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if(gatt !== this@WristbandBleClient.gatt) return
            Log.i(TAG, "MTU changed: mtu=$mtu, status=$status")
            callback.onWristbandStateChanged("MTU $mtu，正在发现服务", false)
            discoverServicesOnce(gatt)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if(gatt !== this@WristbandBleClient.gatt) return
            connectionStage="SERVICES"
            Log.i(TAG, "services discovered: status=$status, count=${gatt.services.size}")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                callback.onWristbandError("腕带服务发现失败：$status")
                return
            }
            val service = gatt.getService(WristbandProtocol.SERVICE_UUID)
            notifyCharacteristic = service?.getCharacteristic(WristbandProtocol.NOTIFY_UUID)
            writeCharacteristic = service?.getCharacteristic(WristbandProtocol.WRITE_UUID)
            val notify = notifyCharacteristic
            if (service == null || notify == null || writeCharacteristic == null) {
                callback.onWristbandError("未找到腕带服务或特征，请确认所选设备")
                return
            }
            val writeProperties = writeCharacteristic?.properties ?: 0
            writeCharacteristic?.writeType = if (
                writeProperties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
            ) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (!gatt.setCharacteristicNotification(notify, true)) {
                callback.onWristbandError("无法开启腕带数据通知")
                return
            }
            val descriptor = notify.getDescriptor(WristbandProtocol.CCCD_UUID)
            if (descriptor == null) {
                callback.onWristbandError("腕带通知特征缺少 CCCD")
                return
            }
            connectionStage="CCCD"
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (!gatt.writeDescriptor(descriptor)) callback.onWristbandError("提交通知订阅失败")
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== this@WristbandBleClient.gatt) return
            if (descriptor.uuid != WristbandProtocol.CCCD_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                notificationReady=true
                connectionStage="READY"
                handshakeTimeout?.let(handler::removeCallbacks)
                callback.onWristbandStateChanged("腕带已就绪", true)
                connectedDevice?.let(callback::onWristbandReady)
                // Optional clock sync is not inserted into the sampling startup transaction.
                // This acquisition path timestamps notifications on the phone.
            } else callback.onWristbandError("腕带通知订阅失败：$status")
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (gatt !== this@WristbandBleClient.gatt) return
            handleNotification(characteristic, characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (gatt === this@WristbandBleClient.gatt) handleNotification(characteristic, value)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            synchronized(this@WristbandBleClient) {
                if (gatt !== this@WristbandBleClient.gatt) return
                if (status != BluetoothGatt.GATT_SUCCESS) failControl("GATT写入失败：$status")
                else { controlWritten = true; finishControl() }
            }
        }
    }

    @Synchronized private fun handleNotification(characteristic: BluetoothGattCharacteristic, data: ByteArray) {
        if (characteristic.uuid != WristbandProtocol.NOTIFY_UUID) return
        replyParser.append(data).forEach { (type, result) ->
            val command = pendingControl
            if (command != null && type == (command.bytes[1].toInt() and 255)) {
                if (result != 1) failControl("${command.label}被拒绝，结果=$result")
                else { controlReply = true; finishControl() }
            }
        }
        // 停止命令之后设备可能仍上报少量已缓存通知，不计入下一次采集会话。
        if (!collectionActive) return
        packetCount++
        byteCount += data.size
        callback.onWristbandData(data.copyOf(), packetCount, byteCount)
        val receivedTimeMs = System.currentTimeMillis()
        val parsed = ecgParser.append(data)
        checksumErrors += parsed.checksumErrors
        for (frame in parsed.frames) {
            lastEcgSequence?.let { previous ->
                val gap = (frame.sequence - previous + 256) % 256
                if (gap > 1) lostEcgFrames += gap - 1
            }
            lastEcgSequence = frame.sequence
            validEcgFrames++
            val now = android.os.SystemClock.elapsedRealtime()
            if (rateAt == 0L) { rateAt = now; rateFrames = validEcgFrames }
            else if (now - rateAt >= 10000) {
                val rate = (validEcgFrames - rateFrames) * 64 * 1000.0 / (now - rateAt)
                val label = "ECG接收速率 %.1f 样本/秒（期望250，非设备采样时钟回读）".format(java.util.Locale.US, rate)
                Log.i(TAG, label)
                callback.onWristbandStateChanged(label, true)
                rateAt = now; rateFrames = validEcgFrames
                if (rateGuard.shouldPause(rate)) {
                    collectionActive = false
                    callback.onWristbandError("连续3个接收窗口速率异常，已暂停数据送入，请停止采集并核对设备模式及链路：$label")
                    return
                }
            }
            callback.onWristbandEcgStatistics(
                validEcgFrames,
                checksumErrors,
                lostEcgFrames,
                frame.millivoltSamples.last()
            )
            callback.onWristbandEcgFrame(frame, receivedTimeMs)
        }
    }

    private val rateGuard = WristbandRateGuard()

    private fun resetCollectionStatistics() {
        rateGuard.reset()
        rateAt = 0; rateFrames = 0
        packetCount = 0
        byteCount = 0
        validEcgFrames = 0
        checksumErrors = 0
        lostEcgFrames = 0
        lastEcgSequence = null
        ecgParser.reset()
    }

    private fun enqueueControl(command: Control): Boolean {
        if (gatt == null || writeCharacteristic == null) return false
        controls.addLast(command)
        pumpControl()
        return pendingControl != null || controls.isNotEmpty()
    }
    private fun finishControl() {
        if (!controlWritten || !controlReply) return
        val done = pendingControl ?: return
        handler.removeCallbacks(controlTimeout)
        pendingControl = null
        Log.i(TAG, "CONTROL_ACK ${done.label}")
        done.success()
        pumpControl()
    }
    private fun failControl(reason: String) {
        val label = pendingControl?.label ?: "腕带命令"
        handler.removeCallbacks(controlTimeout)
        pendingControl = null; controls.clear(); collectionActive = false
        Log.e(TAG, "CONTROL_FAILED $label: $reason")
        callback.onWristbandError("$label：$reason")
    }
    private fun pumpControl() {
        if (pendingControl != null || controls.isEmpty()) return
        val next = controls.removeFirst()
        pendingControl = next; controlWritten = false; controlReply = false
        Log.i(TAG, "CONTROL_REQUEST ${next.label}")
        handler.postDelayed(controlTimeout, 5000)
        if (!submitControl(next.bytes, next.label)) failControl("写入未能提交")
    }
    private fun submitControl(command: ByteArray, label: String): Boolean {
        val currentGatt = gatt
        val characteristic = writeCharacteristic
        if (currentGatt == null || characteristic == null) {
            callback.onWristbandError("腕带尚未就绪，无法${label}")
            return false
        }
        characteristic.value = command
        val submitted = currentGatt.writeCharacteristic(characteristic)
        if (!submitted) callback.onWristbandError("${label}命令未能提交")
        return submitted
    }

    @Synchronized
    private fun discoverServicesOnce(targetGatt: BluetoothGatt) {
        if (targetGatt !== gatt || targetGatt.device.address != connectedDevice?.address || serviceDiscoveryStarted) return
        connectionStage="SERVICES"
        serviceDiscoveryStarted = true
        serviceDiscoveryAttempts++
        callback.onWristbandStateChanged("正在发现腕带服务", false)
        val submitted = targetGatt.discoverServices()
        Log.i(TAG, "discoverServices submitted=$submitted")
        if (!submitted) {
            serviceDiscoveryStarted = false
            if (serviceDiscoveryAttempts < MAX_SERVICE_DISCOVERY_ATTEMPTS) {
                callback.onWristbandStateChanged("服务发现繁忙，正在重试", false)
                handler.postDelayed({ discoverServicesOnce(targetGatt) }, SERVICE_DISCOVERY_RETRY_MS)
            } else callback.onWristbandError("无法启动腕带服务发现，请重新连接")
        }
    }

    private fun showScanDialog() {
        scanDialog = BottomSheetDialog(context, R.style.BottomSheetDialogTheme)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_bluetooth_scan, null)
        val list = view.findViewById<ListView>(R.id.lv_devices)
        scanProgress = view.findViewById(R.id.progress_scanning)
        scanStatus = view.findViewById<TextView>(R.id.tv_scan_status).apply { text = "正在搜索腕带..." }
        listAdapter = DeviceAdapter(context, devices,advertisedNames,discoverySources)
        list.adapter = listAdapter
        list.setOnItemClickListener { _, _, position, _ -> connect(devices[position]) }
        view.findViewById<View>(R.id.btn_close).setOnClickListener { scanDialog?.dismiss() }
        scanDialog?.setContentView(view)
        scanDialog?.setOnDismissListener { stopScan() }
        scanDialog?.show()
    }

    private val scanTimeout = Runnable {
        stopScan()
        if(advertisedNames.values.any { it.equals("heart-sensor-a",true) }) finishScan("已发现heart-sensor-a，请点击连接")
        else startSystemDiscovery()
    }

    private fun startSystemDiscovery() {
        scanStatus?.text="BLE未发现目标，正在使用系统方式搜索腕表（约15秒）"
        scanProgress?.visibility=View.VISIBLE
        val receiver=object:BroadcastReceiver() {
            override fun onReceive(context:Context,intent:Intent) {
                if(discoveryReceiver!==this) return
                if(intent.action==BluetoothDevice.ACTION_FOUND || intent.action==BluetoothDevice.ACTION_NAME_CHANGED) {
                    @Suppress("DEPRECATION") val device=intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                    val name=intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: device.name
                    if(!WristbandDiscoveryPolicy.isTarget(name)) return
                    advertisedNames[device.address]=name!!
                    discoverySources[device.address]="系统发现"
                    if(seenAddresses.add(device.address))devices.add(device)
                    devices.sortBy { if(WristbandDiscoveryPolicy.isTarget(advertisedNames[it.address])) 0 else 1 }
                    listAdapter?.notifyDataSetChanged()
                    scanStatus?.text="已发现heart-sensor-a：${WristbandDiscoveryPolicy.typeLabel(device.type)}"
                } else if(intent.action==BluetoothAdapter.ACTION_DISCOVERY_FINISHED) finishDiscovery()
            }
        }
        discoveryReceiver=receiver
        val filter=IntentFilter(BluetoothDevice.ACTION_FOUND).apply {
            addAction(BluetoothDevice.ACTION_NAME_CHANGED);addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(context,receiver,filter,ContextCompat.RECEIVER_EXPORTED)
        if(adapter?.startDiscovery()!=true) { finishScan("系统发现未能启动，请退出系统蓝牙搜索页后重试");return }
        handler.postDelayed(discoveryTimeout,15000)
    }
    private val discoveryTimeout=Runnable { finishDiscovery() }
    private fun finishDiscovery() {
        val found=devices.firstOrNull { WristbandDiscoveryPolicy.isTarget(advertisedNames[it.address]) }
        val message=if(found!=null) "已发现heart-sensor-a：${WristbandDiscoveryPolicy.typeLabel(found.type)}"
            else "未发现heart-sensor-a（BLE及系统发现均已检查），请确认腕表处于可发现状态"
        finishScan(message)
    }

    private fun finishScan(message: String) {
        stopScan()
        handler.post {
            scanProgress?.visibility = View.INVISIBLE
            scanStatus?.text = message
        }
    }

    private fun stopScan() {
        handler.removeCallbacks(discoveryTimeout)
        discoveryReceiver?.let { receiver ->
            discoveryReceiver=null
            runCatching { context.unregisterReceiver(receiver) }
            if(adapter?.isDiscovering==true) adapter.cancelDiscovery()
        }
        handler.removeCallbacks(scanTimeout)
        scanCallback?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
        scanCallback = null
    }

    private fun closeGattOnly() {
        handshakeTimeout?.let(handler::removeCallbacks)
        handshakeTimeout=null
        resetControls()
        gatt?.close()
        gatt = null
        notifyCharacteristic = null
        writeCharacteristic = null
    }

    private class DeviceAdapter(private val context: Context, private val devices: List<BluetoothDevice>,private val names: Map<String,String>,private val sources: Map<String,String>) : BaseAdapter() {
        override fun getCount() = devices.size
        override fun getItem(position: Int) = devices[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_bluetooth_device, parent, false)
            val device = devices[position]
            view.findViewById<TextView>(R.id.tv_device_name).text = names[device.address] ?: device.name ?: "未命名设备"
            view.findViewById<TextView>(R.id.tv_device_address).text = "${device.address}  ${sources[device.address] ?: ""} / ${WristbandDiscoveryPolicy.typeLabel(device.type)}"
            return view
        }
    }

    companion object {
        private const val TAG = "WristbandBleClient"
        private const val SCAN_DURATION_MS = 20_000L
        private const val MTU_CALLBACK_TIMEOUT_MS = 1_500L
        private const val SERVICE_DISCOVERY_RETRY_MS = 500L
        private const val MAX_SERVICE_DISCOVERY_ATTEMPTS = 5
    }
}
