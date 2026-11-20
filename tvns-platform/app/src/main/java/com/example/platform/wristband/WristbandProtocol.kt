package com.example.platform.wristband

import java.util.UUID

object WristbandProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("FFEE5343-0001-4AE5-8FA0-9FAFD205E455")
    val NOTIFY_UUID: UUID = UUID.fromString("FFEE5343-0001-4AE5-8FA1-9FAFD205E455")
    val WRITE_UUID: UUID = UUID.fromString("FFEE5343-0001-4AE5-8FA2-9FAFD205E455")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    const val REQUESTED_MTU = 420
    val DISABLE_DOWNSAMPLING = byteArrayOf(0xFF.toByte(), 0xF0.toByte(), 0x00, 0x02, 0x06, 0xF7.toByte())

    val START_COLLECTION = byteArrayOf(
        0xFF.toByte(), 0xF0.toByte(), 0x00, 0x02, 0x01, 0xF2.toByte()
    )
    val STOP_COLLECTION = byteArrayOf(
        0xFF.toByte(), 0xF0.toByte(), 0x00, 0x02, 0x02, 0xF3.toByte()
    )

    fun syncTime(timestampMs: Long = System.currentTimeMillis()): ByteArray {
        val command = ByteArray(13)
        command[0] = 0xFF.toByte()
        command[1] = 0xF1.toByte()
        command[2] = 0x00
        command[3] = 0x09
        for (index in 0 until 8) {
            command[4 + index] = ((timestampMs ushr ((7 - index) * 8)) and 0xFF).toByte()
        }
        command[12] = command.take(12).sumOf { it.toInt() and 0xFF }.and(0xFF).toByte()
        return command
    }
}
