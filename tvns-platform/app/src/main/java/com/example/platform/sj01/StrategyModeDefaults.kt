package com.example.platform.sj01

import com.example.platform.tvns.StimParam
import com.example.platform.tvns.StimMode

/** Explicitly refuse units the integer strategy form cannot represent without loss. */
object StrategyModeDefaults {
    fun fromMode(mode:Sj01Mode):StimParam {
        fun number(key:String,scale:Double=1.0):Int {
            val value=(mode.parameters[key] ?: error("设备模式缺少$key"))/scale
            require(value.isFinite() && value>=0 && value<=Int.MAX_VALUE && value==value.toInt().toDouble()) {
                "模式${mode.id}的${key}不是当前表单支持的整数单位，请在设备模式编辑中核对；未截断回填"
            }
            return value.toInt()
        }
        require(mode.type in 0..1) { "设备波形类型不受支持" }
        return StimParam(freq=number("freq"),pulseWidth=number("pw"),
            mode=if(mode.type==0)StimMode.TONIC else StimMode.BURST,
            burstFreq=if(mode.type==1)number("bfreq") else 0,
            burstCount=if(mode.type==1)number("bn") else 0,
            blockOnTime=number("on",1e6),blockOffTime=number("off",1e6),
            currentIntensity=0,durationMinutes=mode.durationMinutes)
    }
}
