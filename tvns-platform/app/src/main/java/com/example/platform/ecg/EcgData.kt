package com.example.platform.ecg

/*
* 三导联 ECG 数据
* */
data class EcgData(
    val statusFlags: Byte,
    val ecg1: Int,
    val ecg2: Int,
    val ecg3: Int
)
