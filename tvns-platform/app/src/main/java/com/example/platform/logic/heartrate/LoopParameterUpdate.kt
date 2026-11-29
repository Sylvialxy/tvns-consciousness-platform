package com.example.platform.logic.heartrate

import com.example.platform.sj01.*

/** One hardware therapy, multiple persisted parameter sets. No output-effect acknowledgement exists. */
object LoopParameterUpdate {
    interface Endpoint {
        suspend fun state(): Sj01Status
        suspend fun save()
        suspend fun select(id: Int)
        suspend fun level(value: Int)
        suspend fun start(id: Int)
    }
    suspend fun execute(endpoint: Endpoint, slot: Int, first: Boolean, maximumLevel: Int,
        valid: () -> Unit, beforeUpdate: (Sj01Status) -> Unit, latestLevel: () -> Int) {
        valid()
        val before=endpoint.state(); valid()
        check(if(first) before.state==TherapyState.IDLE else before.state==TherapyState.RUNNING && before.modeId==slot) {
            "设备疗程状态已改变，不能继续更新参数"
        }
        beforeUpdate(before);valid()
        val target=latestLevel();require(target in 0..maximumLevel)
        endpoint.save();valid()
        if(first) {
            endpoint.select(slot);valid()
            endpoint.level(0);valid()
            endpoint.start(slot);valid()
        }
        endpoint.level(target);valid()
        val after=endpoint.state();valid()
        check(after.state==TherapyState.RUNNING && after.modeId==slot && after.intensity==target) {
            "参数已保存，但设备疗程状态或档位未确认"
        }
    }
}
