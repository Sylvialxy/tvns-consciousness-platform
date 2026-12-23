package com.example.platform.bluetooth

import org.junit.Test

class Sj01NameTest {
    @Test fun onlySj01Candidates() {
        for (name in listOf("SJ01"," sj01 ","SJ01-A")) check(BluetoothClient.matchesSj01(name))
        for (name in listOf(null,"","RS100","heart-sensor-a","notSJ01")) check(!BluetoothClient.matchesSj01(name))
    }
}
