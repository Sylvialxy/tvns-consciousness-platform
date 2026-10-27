package com.example.platform.sj01

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import com.example.platform.controller.MainActivity

/** Do not filter by service UUID: SJ01 advertisements do not contain that UUID. */
@SuppressLint("MissingPermission")
class Sj01DevicePicker(private val activity: MainActivity, private val role: StimulationRole,
    private val manager: Sj01Manager) {
    private val handler = Handler(Looper.getMainLooper())
    private val bluetooth = activity.getSystemService(BluetoothManager::class.java).adapter
    private val devices = linkedMapOf<String, BluetoothDevice>()
    private val labels = ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1)
    private var dialog: AlertDialog? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private val finishScan = Runnable { stopScan(); dialog?.setTitle("选择${role.label} SJ01（扫描结束）") }
    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: ""
            if (name.startsWith("SJ01", ignoreCase = true)) handler.post {
                if (dialog?.isShowing == true) { devices[result.device.address] = result.device; render() }
            }
        }
        override fun onScanFailed(errorCode: Int) { handler.post { dialog?.setTitle("扫描失败($errorCode)，可重新打开") } }
    }
    private fun render() {
        labels.clear()
        devices.forEach { (address, device) -> labels.add("${device.name ?: "SJ01"}\n$address") }
        labels.notifyDataSetChanged()
    }
    fun show() {
        if (bluetooth?.isEnabled != true) {
            AlertDialog.Builder(activity).setMessage("请先打开蓝牙").setPositiveButton("确定", null).show(); return
        }
        manager.state.value.devices.first { it.role == role }.address?.let { address ->
            devices[address] = bluetooth.getRemoteDevice(address)
        }
        render()
        dialog = AlertDialog.Builder(activity).setTitle("选择${role.label} SJ01（扫描中）")
            .setAdapter(labels) { _, index ->
                val device = devices.values.elementAt(index)
                manager.connect(role, device)
            }.setNegativeButton("取消", null).create()
        dialog!!.setOnDismissListener { stopScan() }
        dialog!!.show()
        scanner = bluetooth.bluetoothLeScanner
        try {
            check(scanner != null)
            scanner!!.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed(finishScan, 8000)
        } catch (error: Exception) { dialog?.setTitle("扫描不可用：${error.message}") }
    }
    private fun stopScan() { handler.removeCallbacks(finishScan); runCatching { scanner?.stopScan(callback) }; scanner = null }
    fun close() { stopScan(); dialog?.dismiss(); dialog = null }
}
