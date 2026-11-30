package com.example.platform.sj01

import com.example.platform.tvns.Sj01ConnectionEpoch
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class Sj01ConnectionEpochTest {
    @Test fun sameConnectionIsAccepted() { Sj01ConnectionEpoch(7).verify(7) }
    @Test fun disconnectedAndReconnectedSessionsAreRejected() {
        for(current in listOf(8L,9L)) {
            val error=runCatching { Sj01ConnectionEpoch(7).verify(current) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
        }
    }
    @Test fun cleanupRetainsOriginalConnectionAcrossNonCancellableContext() = runBlocking {
        withContext(Sj01ConnectionEpoch(7)) {
            withContext(NonCancellable) {
                assertEquals(7L,currentCoroutineContext()[Sj01ConnectionEpoch]!!.value)
                assertTrue(runCatching { currentCoroutineContext()[Sj01ConnectionEpoch]!!.verify(9) }.isFailure)
            }
        }
    }
}
