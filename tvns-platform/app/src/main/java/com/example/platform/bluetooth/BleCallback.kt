package com.example.platform.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt

interface BleCallback {
    fun onBleScanResult(device: BluetoothDevice, rssi: Int)
    fun onBleScanFinished()
    fun onBleConnected(gatt: BluetoothGatt?)
    fun onBleDisconnected(gatt: BluetoothGatt?)
    fun onDataReceived(data: ByteArray)
}