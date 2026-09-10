package com.example.platform.wristband

import android.bluetooth.BluetoothDevice

interface WristbandCallback {
    fun onWristbandFound(device: BluetoothDevice, rssi: Int)
    fun onWristbandStateChanged(state: String, connected: Boolean)
    fun onWristbandReady(device: BluetoothDevice)
    fun onWristbandData(data: ByteArray, packetCount: Long, byteCount: Long)
    fun onWristbandEcgStatistics(validFrames: Long, checksumErrors: Long, lostFrames: Long, latestMv: Double)
    fun onWristbandEcgFrame(frame: WristbandEcgFrame, receivedTimeMs: Long)
    fun onWristbandError(message: String)
}
