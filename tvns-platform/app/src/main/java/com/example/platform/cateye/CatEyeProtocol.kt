package com.example.platform.cateye

import java.util.UUID

object CatEyeProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val NOTIFY_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
    val WRITE_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    val START_EEG = hex("AA AA 00 00 05 22 04 02 00 00 D7")
    val STOP_EEG = hex("AA AA 00 00 05 22 04 02 01 00 D6")

    fun isCandidate(name: String?, advertisedServices: Collection<UUID>): Boolean {
        val normalized = name.orEmpty()
        return normalized.contains("UMind", ignoreCase = true) ||
            normalized.startsWith("SMMY", ignoreCase = true) ||
            advertisedServices.any { it == SERVICE_UUID }
    }

    private fun hex(value: String): ByteArray = value.split(' ')
        .map { it.toInt(16).toByte() }
        .toByteArray()
}
