package app.yourneeds.foliocue

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class StreamStartTest {
    @Test fun recoversFromTemporaryServerFailure() = runBlocking {
        var attempts = 0
        val result = retryStreamOpen {
            if (++attempts == 1) throw OrbitHttp(503)
            "chapter 67"
        }
        assertEquals("chapter 67", result)
        assertEquals(2, attempts)
    }

    @Test fun persistentIoFailureStopsAfterSecondAttempt() = runBlocking {
        var attempts = 0
        val error = IOException()
        val result = runCatching { retryStreamOpen { attempts++; throw error } }
        assertSame(error, result.exceptionOrNull())
        assertEquals(2, attempts)
    }

    @Test fun missingFileAndCancelledRequestAreNotRetried() = runBlocking {
        for (error in listOf(OrbitHttp(404), CancellationException())) {
            var attempts = 0
            val result = runCatching { retryStreamOpen { attempts++; throw error } }
            assertSame(error, result.exceptionOrNull())
            assertEquals(1, attempts)
        }
    }

    @Test fun changingChapterCancelsPendingRetry() = runBlocking {
        var attempts = 0
        val firstAttempt = CompletableDeferred<Unit>()
        val load = launch {
            retryStreamOpen {
                attempts++
                firstAttempt.complete(Unit)
                throw IOException()
            }
        }
        firstAttempt.await()
        load.cancelAndJoin()
        assertEquals(1, attempts)
    }
}
