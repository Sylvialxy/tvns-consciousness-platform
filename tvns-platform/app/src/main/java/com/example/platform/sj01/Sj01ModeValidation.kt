package com.example.platform.sj01

import kotlin.math.floor

object Sj01ModeValidation {
    fun validate(values: Map<String, Double>, duration: Int) {
        val allowed = setOf("type", "flags", "freq", "pw", "settle", "dead", "stag", "hold", "uni", "bn", "bfreq", "on", "off")
        require(values.keys.all { it in allowed }) { "存在不支持的模式字段" }
        fun v(key: String) = values[key] ?: 0.0
        require(values.containsKey("type") && v("type") in setOf(0.0, 1.0))
        require(duration in 1..99) { "时长必须为1～99分钟" }
        values.forEach { (key, value) -> require(value.isFinite() && value >= 0) { "$key 必须为非负有限数值" } }
        values.filterKeys { it !in setOf("freq", "bfreq") }.values.forEach { require(it == floor(it)) { "除载波频率和簇频率外，参数必须填写整数" } }
        require(v("freq") in 0.1..9000.0 && kotlin.math.abs(v("freq") * 10 - kotlin.math.round(v("freq") * 10)) < 0.00001) { "频率必须在0.1～9000 Hz范围内，步进为0.1 Hz" }
        require(v("pw") in 50.0..5000000.0) { "脉宽须为50～5,000,000 μs" }
        require(v("flags") in 0.0..3.0 && v("hold") in 0.0..1.0 && v("uni") in 0.0..1.0)
        for (key in listOf("settle", "dead", "stag")) require(v(key) == 0.0 || v(key) in 50.0..1000000.0)
        require(v("bn") in 0.0..1000.0) { "簇内周期数必须为0～1000，0表示关闭簇" }
        require(v("on") in 0.0..600000000.0 && v("off") in 0.0..600000000.0) { "ON和OFF必须在0～600,000,000 μs范围内" }
        if (v("on") > 0) require(v("off") >= 1000) { "ON大于0时，OFF必须至少为1,000 μs" }
        if (v("flags").toInt() and 1 != 0) require(v("on") > 0) { "SHAM模式的ON必须大于0" }
        if (v("type") == 0.0) require(v("bn") == 0.0 && v("bfreq") == 0.0) { "Tonic模式的簇内周期数和簇频率必须为0" }
        val period = floor(720000000.0 / (v("freq") * 10))
        val phase = v("settle") + v("pw") + v("dead") + v("stag")
        require(if (v("uni") == 1.0) v("pw") * 72 <= period else 2 * phase * 72 <= period) { "频率与脉宽组合不符合设备时序" }
        if (v("bn") > 0) {
            require(v("bfreq") in 0.1..9000.0 && kotlin.math.abs(v("bfreq") * 10 - kotlin.math.round(v("bfreq") * 10)) < 0.00001) { "频率必须在0.1～9000 Hz范围内，步进为0.1 Hz" }
            require(v("bn") <= floor(floor(720000000.0 / (v("bfreq") * 10)) / (period + 1))) { "簇内周期数与频率组合不符合设备时序" }
        }
        if (v("uni") == 0.0 && v("dead") == 0.0 && v("stag") == 0.0) {
            require((2 * phase + 50) * 40 <= floor(400000000.0 / (v("freq") * 10))) { "波形未保留50微秒空闲段" }
        }
    }
}
