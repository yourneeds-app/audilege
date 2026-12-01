package app.yourneeds.foliocue

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadingSyncTest {
    @Test fun attachingThePhoneToCarPlaybackKeepsTheAcknowledgedPosition() = runBlocking {
        val server = Server()
        val prefs = preferences()
        val key = UUID.randomUUID().toString()
        val openingSnapshot = server.progress()
        val player = ReadingSync.open(server, openingSnapshot, prefs, key)
        player.remember(narrated(2).put("positionSeconds", .325))
        assertEquals(SyncState.Synced, player.flush())

        val reader = ReadingSync.open(server, openingSnapshot, prefs, key)
        assertSame(player, reader)
        assertEquals(.325, reader.resume!!.getDouble("positionSeconds"), .001)
        assertEquals(SyncState.Synced, reader.refresh())
        reader.remember(narrated(2).put("positionSeconds", .8))
        assertEquals(SyncState.Synced, reader.flush())
        assertEquals(.8, server.row.getDouble("positionSeconds"), .001)

        server.row = narrated(4).put("positionSeconds", 6.0)
        assertEquals(SyncState.Conflict, reader.refresh())
    }

    @Test fun hearingFurtherIntoTheSameFragmentStillNeedsSync() = runBlocking {
        val server = Server()
        val start = narrated(2).put("positionSeconds", 0.0)
        server.row = start
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        val later = JSONObject(start.toString()).put("positionSeconds", 40.625)
        bridge.remember(later)
        assertEquals(SyncState.Pending, bridge.state)
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(40.625, server.row.getDouble("positionSeconds"), .001)
        assertEquals(1, server.writes)
    }
    @Test fun sameAudioMarkerStillNeedsToUploadNewCompletion() {
        val local = JSONObject().put("source", "narration").put("mediaOverlayFragment", "last#word")
            .put("mediaOverlaySectionIndex", 3).put("percentage", 100)
        val remote = JSONObject(local.toString()).put("percentage", 99)
        assertFalse(serverHasCandidate(remote, local))
        remote.put("percentage", 100)
        assertTrue(serverHasCandidate(remote, local))
    }

    private fun preferences(): SharedPreferences {
        val values = mutableMapOf<String, Any>()
        fun editor(): SharedPreferences.Editor {
            val changes = mutableMapOf<String, Any?>()
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
                when (method.name) {
                    "putString", "putLong", "putInt", "putFloat" -> { changes[args[0] as String] = args[1]; proxy }
                    "remove" -> { changes[args[0] as String] = null; proxy }
                    "apply" -> {
                        changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                        null
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            } as SharedPreferences.Editor
        }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString", "getLong", "getInt", "getFloat" -> values[args[0]] ?: args[1]
                "edit" -> editor()
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SharedPreferences
    }

    @Test fun podcastPreferencesShareOnlyTheirShowWhileJournalKeepsEditionAndProfileSeparate() {
        val p = preferences()
        fun episode(profile: String, name: String, show: String): PlaybackJournal {
            val file = java.io.File(profile, name)
            p.edit().putString("podcast.${keyOf(file.absolutePath)}", JSONObject().put("key", show).toString()).apply()
            return PlaybackJournal(p, file, null)
        }
        p.edit().putFloat("speed", 1.25f).apply()
        val first = episode("p1", "first", "test-show")
        val second = episode("p1", "second", "test-show")
        val other = episode("p1", "other", "other-show")
        assertEquals(1.25f, first.rate, .001f)
        first.rate = 1.5f
        first.introSeconds = 20
        assertEquals(1.5f, second.rate, .001f)
        assertEquals(20, second.introSeconds)
        assertEquals(1.25f, other.rate, .001f)
        assertEquals(0, episode("p2", "first", "test-show").introSeconds)
        for (i in 0..44) first.record(i, 1000, AudioCheckpoint.Jump)
        first.record(44, 1250, AudioCheckpoint.Jump)
        first.record(44, 1500, AudioCheckpoint.Timer)
        val restored = episode("p1", "first", "test-show").history()
        assertEquals(40, restored.size)
        assertEquals(AudioCheckpoint.Timer, restored.first().reason)
        assertEquals(1000, restored[1].elapsedMs)
        assertEquals(44, restored[1].chapter)
        assertTrue(second.history().isEmpty())
    }

    private fun place(n: Int) = JSONObject().put("source", "text").put("cfi", "epubcfi(/6/2!/4/$n)")
        .put("percentage", n)

    private class Server(var row: JSONObject = JSONObject()) : ProgressEndpoint {
        var writes = 0
        var receive: (() -> Unit)? = null
        var offline = false
        override fun progress(): JSONObject {
            if (offline) throw java.io.IOException("Network unavailable")
            return JSONObject(row.toString())
        }
        override fun updateProgress(body: JSONObject, previous: JSONObject): ProgressReceipt? {
            row = JSONObject(body.toString())
            writes++
            receive?.invoke()
            return null
        }
    }

    @Test fun reconnectWritesBackwardsAndAvoidsDuplicatingAnAcknowledgedWrite() = runBlocking {
        val server = Server(place(8))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(place(2))
        assertEquals(SyncState.Pending, bridge.state)
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(place(2).getString("cfi"), server.row.getString("cfi"))
        bridge.remember(place(2))
        assertEquals(SyncState.Synced, bridge.state)
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(1, server.writes)
    }

    @Test fun transportFailureKeepsLatestCheckpointUntilVerifiedRetry() = runBlocking {
        val server = Server(place(2))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        server.offline = true
        bridge.remember(place(4))
        try { bridge.flush(); fail("Expected network error") } catch (_: java.io.IOException) { }
        assertEquals(SyncState.Unavailable, bridge.state)
        bridge.remember(place(6))
        assertEquals(SyncState.Unavailable, bridge.state)
        server.offline = false
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(1, server.writes)
        assertEquals(place(6).getString("cfi"), server.row.getString("cfi"))
    }

    @Test fun secondDeviceMovedWhileOfflineOffersBothPositionsAndChecksAgainOnConfirmation() = runBlocking {
        val server = Server(place(6))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(place(4))
        server.row = place(8)
        assertEquals(SyncState.Conflict, bridge.flush())
        assertEquals(4, bridge.local!!.getInt("percentage"))
        assertEquals(8, bridge.remote!!.getInt("percentage"))
        server.row = place(10)
        assertEquals(SyncState.Conflict, bridge.flush(true))
        assertEquals(0, server.writes)
        assertEquals(SyncState.Synced, bridge.flush(true))
        assertEquals(4, server.row.getInt("percentage"))
    }

    @Test fun freshLocalMovementDuringAnUploadStaysQueued() = runBlocking {
        val server = Server()
        val bridge = ReadingSync.open(server, null, preferences(), UUID.randomUUID().toString())
        bridge.remember(place(2))
        server.receive = { bridge.remember(place(4)) }
        assertEquals(SyncState.Pending, bridge.flush())
        assertEquals(4, bridge.pending!!.getInt("percentage"))
        server.receive = null
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(4, server.row.getInt("percentage"))
    }

    @Test fun externalChangeWhenIdleCanBeAdoptedWithoutWriting() = runBlocking {
        val server = Server(place(4))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        server.row = place(2)
        assertEquals(SyncState.Conflict, bridge.refresh())
        bridge.discardLocal()
        assertEquals(2, bridge.resume!!.getInt("percentage"))
        assertNull(bridge.pending)
        assertEquals(0, server.writes)
    }

    @Test fun firstSuccessfulReadAdoptsTheServerWhenThereIsNoLocalCheckpoint() = runBlocking {
        val server = Server(place(6))
        val bridge = ReadingSync.open(server, null, preferences(), UUID.randomUUID().toString())
        server.offline = true
        try { bridge.refresh(); fail("Expected network error") } catch (_: java.io.IOException) { }
        assertEquals(SyncState.Unavailable, bridge.flush())
        server.offline = false
        assertEquals(SyncState.Synced, bridge.refresh())
        assertEquals(place(6).getString("cfi"), bridge.resume!!.getString("cfi"))
        assertEquals(0, server.writes)
    }

    @Test fun serverVersionDeterminesWhetherNarrationFieldsAreNeededForTextWrites() {
        val legacy = JSONObject().put("mediaOverlayFragment", "chapter.xhtml#first")
            .put("koreaderProgress", "locator").put("percentage", 1.0)
        val modern = JSONObject(legacy.toString()).put("textUpdatedAt", JSONObject.NULL)
        assertTrue(writePayload(place(3), legacy).has("mediaOverlayFragment"))
        val body = writePayload(place(3), modern)
        assertFalse(body.has("mediaOverlayFragment"))
        assertEquals("locator", body.getString("koreaderProgress"))
        assertTrue(samePosition(JSONObject(), JSONObject().put("percentage", 0).put("textUpdatedAt", JSONObject.NULL)))
    }

    private fun narrated(n: Int) = place(n).put("source", "narration")
        .put("mediaOverlayFragment", "chapter.xhtml#word$n").put("mediaOverlaySectionIndex", 0)

    private class RewindServer : ProgressEndpoint {
        var row = JSONObject().put("percentage", 8).put("cfi", "epubcfi(/6/2!/4/8)")
            .put("textUpdatedAt", "2026-11-24T08:00:00Z")
        val writes = mutableListOf<String>()
        var afterNarration: (() -> Unit)? = null
        override fun progress() = JSONObject(row.toString())
        override fun updateProgress(body: JSONObject, previous: JSONObject): ProgressReceipt? {
            val source = body.getString("source")
            writes.add(source)
            if (source == "narration") {
                row.put("mediaOverlayFragment", body.getString("mediaOverlayFragment"))
                    .put("mediaOverlaySectionIndex", body.getInt("mediaOverlaySectionIndex"))
                    .put("narrationUpdatedAt", "2026-11-24T09:00:00Z")
                afterNarration?.invoke()
            } else {
                assertFalse(body.has("mediaOverlayFragment"))
                row.put("cfi", body.getString("cfi")).put("percentage", body.getDouble("percentage"))
                    .put("textUpdatedAt", "2026-11-24T09:00:01Z")
            }
            return null
        }
    }

    @Test fun listeningBackwardsAlsoRepositionsTheBrowserAndRetriesHalfFinishedWrites() = runBlocking {
        val server = RewindServer()
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        val candidate = narrated(2)
        bridge.remember(candidate)
        server.afterNarration = { throw java.io.IOException("Lost reply after saving the marker") }
        try { bridge.flush(); fail("Expected offline retry") } catch (_: java.io.IOException) { }
        server.afterNarration = null
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(candidate.getString("cfi"), server.row.getString("cfi"))
        assertEquals(candidate.getString("mediaOverlayFragment"), server.row.getString("mediaOverlayFragment"))
        assertEquals(listOf("narration", "text"), server.writes)
    }

    @Test fun listeningDoesNotOverwriteAnotherDevicesNewerTextWhileRewinding() = runBlocking {
        val server = RewindServer()
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(narrated(2))
        server.afterNarration = {
            server.row.put("cfi", place(6).getString("cfi")).put("textUpdatedAt", "2026-11-24T09:00:02Z")
        }
        assertEquals(SyncState.Conflict, bridge.flush())
        assertEquals(listOf("narration"), server.writes)
        assertEquals(place(6).getString("cfi"), server.row.getString("cfi"))
    }

    @Test fun listeningContinuesDuringALostReplyAndUploadsTheNewestWord() = runBlocking {
        val server = RewindServer()
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(narrated(2))
        server.afterNarration = {
            bridge.remember(narrated(4))
            throw java.io.IOException("Lost first reply while playback was running")
        }
        try { bridge.flush(); fail("Expected offline retry") } catch (_: java.io.IOException) { }
        server.afterNarration = null
        assertEquals(SyncState.Synced, bridge.flush())
        assertEquals(narrated(4).getString("cfi"), server.row.getString("cfi"))
        assertEquals(narrated(4).getString("mediaOverlayFragment"), server.row.getString("mediaOverlayFragment"))
        assertEquals(listOf("narration", "narration", "text"), server.writes)
    }

    @Test fun acceptsTheServersOwnSentenceCfiWhenNarrationAlsoMovedText() {
        val candidate = narrated(2)
        val saved = JSONObject(candidate.toString()).put("cfi", "epubcfi(/6/2[item]!/4/2[word]/1:0)")
            .put("narrationUpdatedAt", "2026-11-24T09:00:00Z").put("textUpdatedAt", "2026-11-24T09:00:00Z")
        assertTrue(serverHasCandidate(saved, candidate))
        saved.put("textUpdatedAt", "2026-11-24T08:00:00Z")
        assertFalse(serverHasCandidate(saved, candidate))
    }

    @Test fun readingAtAnExistingTextCfiStillSupersedesMoreRecentListening() {
        val earlier = narrated(8).put("cfi", place(2).getString("cfi"))
            .put("narrationUpdatedAt", "2026-11-24T09:00:00Z").put("textUpdatedAt", "2026-11-24T08:00:00Z")
        val selected = place(2)
        assertFalse(serverHasCandidate(earlier, selected))
        val newer = JSONObject(earlier.toString()).put("textUpdatedAt", "2026-11-24T10:00:00Z")
        assertTrue(serverHasCandidate(newer, selected))
        assertFalse(samePosition(earlier, newer))
    }
}
