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

    private fun checkpoint(seconds: Int, tick: Int): JSONObject {
        val stamp = "2026-12-15T08:20:00.12300${tick}Z"
        return narrated(2).put("positionSeconds", seconds).put("percentage", seconds)
            .put("updatedAt", stamp).put("narrationUpdatedAt", stamp).put("resumeMode", "listen")
    }

    @Test fun delayedOpenAndRefreshCannotReplaceANewerServerCheckpoint() = runBlocking {
        val key = UUID.randomUUID().toString()
        val prefs = preferences()
        val server = Server(checkpoint(45, 2))
        val bridge = ReadingSync.open(server, server.progress(), prefs, key)
        server.row = checkpoint(70, 1)
        ReadingSync.open(server, server.progress(), prefs, key)
        assertEquals(SyncState.Synced, bridge.refresh())
        assertEquals(45, bridge.resume!!.getInt("positionSeconds"))
        assertEquals(45, JSONObject(prefs.getString("$key.sync.base", null)!!).getInt("positionSeconds"))
        server.row = checkpoint(8, 3)
        ReadingSync.open(server, server.progress(), prefs, key)
        assertEquals(8, bridge.resume!!.getInt("positionSeconds"))
        assertEquals(0, server.writes)
    }

    @Test fun anEmptyServerRowCannotHideALocalPassageOrEraseAPreviousReceipt() = runBlocking {
        val key = UUID.randomUUID().toString()
        val prefs = preferences()
        prefs.edit().putString("$key.passage", checkpoint(45, 1).toString()).apply()
        val server = Server(JSONObject().put("percentage", 0).put("updatedAt", JSONObject.NULL))
        val bridge = ReadingSync.open(server, server.progress(), prefs, key)
        assertEquals(45, bridge.resume!!.getInt("positionSeconds"))
        ReadingSync.open(server, checkpoint(60, 2), prefs, key)
        ReadingSync.open(server, server.progress(), prefs, key)
        assertEquals(SyncState.Conflict, bridge.refresh())
        ReadingSync.open(server, checkpoint(25, 1), prefs, key)
        assertEquals(60, bridge.resume!!.getInt("positionSeconds"))
        assertEquals(60, JSONObject(prefs.getString("$key.sync.base", null)!!).getInt("positionSeconds"))
        assertEquals(0, server.writes)
    }

    @Test fun zeroFromAPreparingDecoderCannotReplaceAnOfflineCheckpointOrResetAnotherDevice() = runBlocking {
        val server = Server(checkpoint(35, 1))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(narrated(2).put("positionSeconds", 54.0))
        val zero = narrated(2).put("percentage", 0).put("positionSeconds", 0)
        bridge.remember(zero)
        assertEquals(54, bridge.pending!!.getInt("positionSeconds"))
        server.row = checkpoint(35, 2) // the same cue has been revisited on a second device
        assertEquals(SyncState.Conflict, bridge.flush())
        assertEquals(0, server.writes)
        bridge.discardLocal()
        bridge.remember(zero)
        assertNull(bridge.pending)
        bridge.remember(zero.put("explicitSeek", true))
        assertEquals(SyncState.Synced, bridge.flush())
        assertTrue(server.row.getBoolean("explicitSeek"))
        assertEquals(0, server.row.getInt("positionSeconds"))
    }

    @Test fun unmarkedZeroFromAnOlderAppIsNeverAutomaticallyReplayedOnReconnect() = runBlocking {
        val key = UUID.randomUUID().toString()
        val prefs = preferences()
        val server = Server(checkpoint(35, 1))
        prefs.edit().putString("$key.sync.base", server.row.toString())
            .putString("$key.sync.pending", narrated(2).put("positionSeconds", 0).put("percentage", 0).toString()).apply()
        val bridge = ReadingSync.open(server, null, prefs, key)
        assertEquals(SyncState.Conflict, bridge.flush())
        assertEquals(0, server.writes)
        assertEquals(35, bridge.resume!!.getInt("positionSeconds"))
        assertEquals(SyncState.Synced, bridge.flush(true))
        assertTrue(server.row.getBoolean("explicitSeek"))
    }

    @Test fun anotherDeviceMayExplicitlyRestartEvenWithinTheSameMillisecond() {
        val key = UUID.randomUUID().toString()
        val prefs = preferences()
        val server = Server(checkpoint(35, 1))
        val bridge = ReadingSync.open(server, server.progress(), prefs, key)
        ReadingSync.open(server, checkpoint(0, 2), prefs, key)
        assertEquals(SyncState.Conflict, bridge.state)
        assertEquals(35, bridge.resume!!.getInt("positionSeconds"))
        ReadingSync.open(server, checkpoint(0, 3).put("explicitSeek", true), prefs, key)
        assertEquals(SyncState.Synced, bridge.state)
        assertEquals(0, bridge.resume!!.getInt("positionSeconds"))
    }

    @Test fun matchingAudioFromALostReplyCannotSupersedeTheOtherDevicesLaterText() = runBlocking {
        val server = Server(checkpoint(8, 1))
        val bridge = ReadingSync.open(server, server.progress(), preferences(), UUID.randomUUID().toString())
        bridge.remember(narrated(2).put("positionSeconds", 15))
        server.receive = {
            bridge.remember(narrated(2).put("positionSeconds", 18))
            throw java.io.IOException("Interrupted after saving the audio")
        }
        try { bridge.flush(); fail("Expected lost reply") } catch (_: java.io.IOException) { }
        server.receive = null
        server.row = checkpoint(15, 2).put("textUpdatedAt", "2026-12-15T08:20:00.123003Z")
            .put("updatedAt", "2026-12-15T08:20:00.123003Z")
        assertEquals(SyncState.Conflict, bridge.flush())
        assertEquals(1, server.writes)
    }

    @Test fun restartIntentAndRemainingDurationRoundTripThroughTheGroupedProtocol() {
        val latest = checkpoint(35, 1)
        val restart = narrated(2).put("positionSeconds", 0).put("percentage", 0)
            .put("explicitSeek", true).put("resumeMode", "listen").put("remainingSeconds", 90.5)
        val payload = writePayload(restart, latest)
        val write = groupedProgressWrite(7L, payload, latest).getJSONArray("writes").getJSONObject(0)
        assertTrue(write.getBoolean("explicitSeek"))
        assertEquals(latest.getString("updatedAt"), write.getString("editedAt"))
        assertEquals(90.5, write.getJSONObject("narration").getDouble("remainingSeconds"), .001)
        val stamp = "2026-12-15T08:20:00.123002Z"
        val row = JSONObject("""{"fileId":7,"resumeMode":"listen","explicitSeek":true,"percentage":0,
            "updatedAt":"$stamp","koreader":null,"text":{"cfi":null,"page":null,"updatedAt":null},
            "narration":{"seconds":0,"fragment":"chapter.xhtml#word2","sectionIndex":0,"remainingSeconds":90.5,
              "percentage":0,"updatedAt":"$stamp"},
            "kobo":{"source":null,"type":null,"value":null,"contentPercent":null}}""")
        val result = JSONObject().put("items", org.json.JSONArray().put(row)).groupedPosition(7L)
        assertTrue(result.getBoolean("explicitSeek"))
        assertFalse(writePayload(restart, JSONObject()).has("explicitSeek"))
    }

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
