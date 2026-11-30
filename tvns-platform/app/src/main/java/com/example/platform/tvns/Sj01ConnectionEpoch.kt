package com.example.platform.tvns

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A transaction belongs to one physical BLE connection, including cleanup. */
internal class Sj01ConnectionEpoch(val value: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Sj01ConnectionEpoch>
    fun verify(current: Long) {
        check(value == current) { "蓝牙连接已变化，旧操作已取消，请重新操作" }
    }
}
