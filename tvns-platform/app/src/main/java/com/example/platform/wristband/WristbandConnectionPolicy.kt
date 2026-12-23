package com.example.platform.wristband

internal object WristbandConnectionPolicy {
    fun retryHandshake(status: Int, attempts: Int, ready: Boolean, collecting: Boolean) =
        status==19 && attempts<2 && !ready && !collecting
}
