package com.example.platform.sj01

import java.math.BigDecimal

object AirCurrentProtocol {
    fun rawCode(text:String):Int = text.trim().toIntOrNull()?.also { require(it in 1..65535) { "原始DAC码须为1～65535；停止使用写0" } } ?: throw IllegalArgumentException("请输入整数DAC码1～65535")
    fun rawTarget(code:Int):ByteArray {
        require(code in 0..65535)
        return byteArrayOf(2,code.toByte(),(code shr 8).toByte())
    }
    fun microamps(text: String): Int {
        val value = try { BigDecimal(text.trim()).multiply(BigDecimal(1000)).intValueExact() }
        catch (e: Exception) { throw IllegalArgumentException("请输入0.1～13.3 mA，步进0.1 mA") }
        require(value in 100..13300 && value % 100 == 0) { "目标电流须为0.1～13.3 mA，步进0.1 mA" }
        return value
    }
    fun target(op: Int, ua: Int): ByteArray {
        require(op == 6 || op == 8)
        require((ua == 0 && op == 6) || (ua in 100..13300 && ua % 100 == 0))
        return byteArrayOf(op.toByte(), ua.toByte(), (ua shr 8).toByte())
    }
    data class Status(val op:Int,val result:Int,val owned:Boolean,val busy:Boolean,val route:Int,
        val gate:Boolean,val wave:Int,val code:Int) {
        val zero get() = !busy && !gate && wave == 0 && code == 0
        val output get() = owned && route in 1..2 && gate && wave == 1
    }
    fun decode(data:ByteArray, op:Int):Status {
        require(data.size==11 && (data[0].toInt() and 255)==op) { "电流应答子命令或长度错误" }
        fun u(i:Int)=data[i].toInt() and 255
        require(u(2) in 0..1 && u(3) in 0..1 && u(5) in 0..1 && u(4) in 0..2 && u(6) in 0..4)
        return Status(op,u(1),u(2)==1,u(3)==1,u(4),u(5)==1,u(6),u(7)+256*u(8))
    }
}
