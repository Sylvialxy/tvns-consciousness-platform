package com.example.platform.ecg

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A packet is never processed on the submitting thread. Rebuild windows after loss. */
internal class OrderedEcgWorker(name: String, capacity: Int = 5,
    private val onFailure: (Exception) -> Unit) {
    private val gap = AtomicBoolean()
    private val executor = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(capacity),
        java.util.concurrent.ThreadFactory { task -> Thread(task, name).apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }

    @Synchronized fun discardPending() {
        executor.queue.clear()
        gap.set(false)
    }

    @Synchronized fun submit(work: (Boolean) -> Unit) {
        // Only this producer adds tasks. The consumer can only free slots.
        val overflow = executor.queue.remainingCapacity() == 0
        if (overflow) executor.queue.clear()
        executor.execute {
            val failed = gap.getAndSet(false)
            try {
                work(overflow || failed)
            } catch (error: Exception) {
                gap.set(true)
                onFailure(error)
            }
        }
    }
}
