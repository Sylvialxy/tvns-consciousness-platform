package com.example.platform.sj01

import com.example.platform.tvns.awaitSj01Transaction
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class Sj01TransactionAwaitTest {
    @Test fun cancelledReadKeepsLockUntilReplyAndCannotContinueStartup() = runBlocking {
        val mutex=Mutex()
        val response=CompletableFuture<ByteArray>()
        var started=false
        var stopped=false
        val reading=launch(start=CoroutineStart.UNDISPATCHED) {
            mutex.withLock {
                awaitSj01Transaction { response }
                started=true
            }
        }
        reading.cancel()
        val stopping=launch(start=CoroutineStart.UNDISPATCHED) { mutex.withLock { stopped=true } }
        assertTrue(mutex.isLocked);assertFalse(stopped);assertFalse(reading.isCompleted)
        response.complete(byteArrayOf(1))
        reading.join();stopping.join()
        assertFalse(started);assertTrue(stopped)
    }
    @Test fun transportFailureReleasesLockForCleanup() = runBlocking {
        val mutex=Mutex()
        val response=CompletableFuture<ByteArray>()
        val reading=launch(start=CoroutineStart.UNDISPATCHED) {
            mutex.withLock { runCatching { awaitSj01Transaction { response } } }
        }
        reading.cancel()
        assertTrue(mutex.isLocked)
        response.completeExceptionally(IllegalStateException("transport timeout"))
        reading.join()
        assertFalse(mutex.isLocked)
    }
    @Test fun alreadyCancelledCallerDoesNotSend() = runBlocking {
        var sent=false
        val reading=launch(start=CoroutineStart.LAZY) { awaitSj01Transaction<Int> { sent=true;CompletableFuture.completedFuture<Int>(1) } }
        reading.cancel();reading.join()
        assertFalse(sent)
    }
}

