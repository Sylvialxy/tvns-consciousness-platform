package com.example.platform.sj01

data class DeviceSnapshot(val status:Sj01Status, val serial:String?, val rawMv:Int?, val filteredMv:Int?,
    val waveState:Int?, val filterEnabled:Boolean?, val updatedAtMs:Long, val timeSyncText:String?)
