package com.example.platform.tvns

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Keep the caller's communication mutex until the BLE reply or its transport timeout.
 * The protocol has no request IDs: abandoning a sent request must not admit another one.
 */
internal suspend fun <T> awaitSj01Transaction(send: () -> CompletableFuture<T>): T {
    currentCoroutineContext().ensureActive()
    val reply = withContext(NonCancellable) {
        suspendCoroutine<T> { continuation ->
            send().whenComplete { value, error ->
                if (error != null) continuation.resumeWithException(error)
                else continuation.resume(value)
            }
        }
    }
    currentCoroutineContext().ensureActive()
    return reply
}
