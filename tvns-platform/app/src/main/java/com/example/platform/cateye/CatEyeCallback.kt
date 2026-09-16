package com.example.platform.cateye

import android.bluetooth.BluetoothDevice

interface CatEyeCallback {
    fun onCatEyeFound(device: BluetoothDevice, rssi: Int)
    fun onCatEyeStateChanged(state: String, ready: Boolean)
    fun onCatEyeReady(device: BluetoothDevice)
    fun onCatEyeData(data: ByteArray, packetCount: Long, byteCount: Long)
    fun onCatEyeEegStatistics(validFrames: Long, checksumErrors: Long, sampleCount: Long, latestRaw: Short?)
    fun onCatEyeEegFrame(frame: CatEyeEegFrame, receivedTimeMs: Long)
    fun onCatEyeError(message: String)
}
