package com.example.platform.wristband
internal object WristbandDiscoveryPolicy {
    fun isTarget(name:String?)=name?.trim()?.equals("heart-sensor-a",true)==true
    fun supportsGatt(type:Int)=type!=1
    fun typeLabel(type:Int)=when(type) { 1->"Classic only";2->"BLE";3->"Dual mode";else->"Unknown" }
}
