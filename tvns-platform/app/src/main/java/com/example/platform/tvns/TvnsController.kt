package com.example.platform.tvns

import com.example.platform.sj01.Sj01Manager
import com.example.platform.sj01.StimulationRole

/** All UI and strategy commands share the SJ01 coordinator and confirmed state. */
class TvnsController(val devices: Sj01Manager) {
    fun start(param: StimParam) = devices.start(params = param)
    fun startRole(role: StimulationRole) = devices.start(role)
    fun stop() = devices.stopAll()
    fun updateIntensity(level: Int) = devices.setIntensity(level)
    fun updateFrequency(frequency: Int) = devices.updateFrequency(frequency)
    fun updateParameters(param: StimParam) = devices.start(params = param)
}
