package app.yourneeds.foliocue

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSyncContractTest {
    @Test fun resolvesWordAndPhraseAtSharedPlaybackPositions() {
        val source = requireNotNull(javaClass.getResourceAsStream("/reader-sync.json"))
        val fixture = source.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        assertEquals(1, fixture.getInt("version"))
        val cases = fixture.getJSONArray("cases")
        val results = JSONObject()
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            results.put(case.getString("id"), checkCase(case))
        }

        // The browser comparison uses the actual native results to drive the shipped WebView scripts.
        System.getenv("AUDILEGE_SYNC_MARKS")?.let { File(it).writeText(results.toString(), Charsets.UTF_8) }
    }

    private fun checkCase(case: JSONObject): JSONObject {
        val entries = case.getJSONArray("cues")
        val cues = (0 until entries.length()).map { i ->
            val cue = entries.getJSONObject(i)
            Cue(cue.nullableString("id"), cue.getString("track"), cue.getInt("begin"), cue.getInt("end"))
        }
        val (timed, pauses) = encodeTimedWordAnchors(cues)
        val timeline = CueTimeline(cues, 0)
        val delayMs = case.optInt("delayMs", 0)
        val checks = case.getJSONArray("checks")
        val observations = JSONArray()
        for (i in 0 until checks.length()) {
            val check = checks.getJSONObject(i)
            val at = check.getInt("at")
            timeline.seek(check.getInt("from"))
            val marks = when (timeline.advance(at, trackEnded = false)) {
                CueAdvance.CONTINUE -> timeline.readAlongMarks(at, delayMs)
                else -> ReadAlongMarks(null, null)
            }
            val message = "${case.getString("id")}, sample ${i + 1} at ${at}ms"
            assertEquals("$message (word)", check.nullableString("word"), marks.word)
            assertEquals("$message (phrase)", check.nullableString("phrase"), marks.phrase)
            observations.put(JSONObject().put("word", marks.word ?: JSONObject.NULL)
                .put("phrase", marks.phrase ?: JSONObject.NULL))
        }
        return JSONObject().put("ids", JSONArray(timed)).put("pauses", JSONArray(pauses)).put("marks", observations)
    }

    private fun JSONObject.nullableString(key: String): String? =
        if (get(key) === JSONObject.NULL) null else getString(key)
}
