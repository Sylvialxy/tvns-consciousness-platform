package com.example.platform.sj01

import java.time.*

/** Protocol calendar is always Beijing time, independent of the phone's display timezone. */
object Sj01Clock {
    private val beijing = ZoneOffset.ofHours(8)
    fun encode(instant: Instant): ByteArray {
        val time = instant.atOffset(beijing)
        require(time.year in 2000..2099)
        fun bcd(n: Int) = ((n / 10 shl 4) or (n % 10)).toByte()
        return byteArrayOf(bcd(time.second), bcd(time.minute), bcd(time.hour), bcd(time.dayOfMonth),
            bcd(time.monthValue), bcd(time.dayOfWeek.value % 7), bcd(time.year % 100))
    }
    fun decode(data: ByteArray): Instant {
        require(data.size == 7)
        fun number(index: Int): Int {
            val value = data[index].toInt() and 255
            require(value and 15 <= 9 && value shr 4 <= 9)
            return (value shr 4) * 10 + (value and 15)
        }
        val time = LocalDateTime.of(2000 + number(6), number(4), number(3), number(2), number(1), number(0))
        require(number(5) == time.dayOfWeek.value % 7)
        return time.toInstant(beijing)
    }
}
