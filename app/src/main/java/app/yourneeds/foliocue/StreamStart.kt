package app.yourneeds.foliocue

import java.io.IOException
import kotlinx.coroutines.delay

/** Reopening resolves fresh stream credentials and creates a new media player at the same cue. */
internal suspend fun <T> retryStreamOpen(open: suspend () -> T): T {
    try {
        return open()
    } catch (failure: OrbitHttp) {
        if (failure.status !in 500..599 && failure.status != 408) throw failure
    } catch (_: IOException) {
        // The socket or the Android media reader can fail while the stream is warming up.
    }
    delay(350)
    return open()
}
