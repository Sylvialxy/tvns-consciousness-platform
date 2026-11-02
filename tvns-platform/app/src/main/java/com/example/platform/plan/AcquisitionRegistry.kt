package com.example.platform.plan

/** File identities only; no assertion of hardware synchronization. Updated on the main thread. */
object AcquisitionRegistry {
    var ecgSession: String? = null
    var ecgDirectory: String? = null
    var ecgRecording: Boolean = false
    var lastEcgFrameAt: Long = 0
}
