package app.yourneeds.foliocue

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSyncContractTest {
    @Test fun sendsTheChapterTimelineAndActualPlaybackSamplesToTheReader() {
        val source = requireNotNull(javaClass.getResourceAsStream("/reader-sync.json"))
        val fixture = source.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        assertEquals(1, fixture.getInt("version"))
        val cases = fixture.getJSONArray("cases")
        val results = JSONObject()
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            results.put(case.getString("id"), checkCase(case))
        }

        // The browser comparison feeds the shipped WebView adapter exactly these native inputs.
        System.getenv("AUDILEGE_SYNC_MARKS")?.let { File(it).writeText(results.toString(), Charsets.UTF_8) }
    }

    private fun checkCase(case: JSONObject): JSONObject {
        val entries = case.getJSONArray("cues")
        val cues = (0 until entries.length()).map { i ->
            val cue = entries.getJSONObject(i)
            Cue(cue.nullableString("id"), cue.getString("track"), cue.getInt("begin"), cue.getInt("end"))
        }
        val rows = JSONArray(encodeReadAlongTimeline(cues))
        assertEquals(entries.length(), rows.length())
        val trackIds = cues.map { it.audio }.distinct()
        for (i in cues.indices) {
            val row = rows.getJSONArray(i)
            assertEquals(cues[i].fragment, if (row.isNull(0)) null else row.getString(0))
            assertEquals(cues[i].audio, trackIds[row.getInt(1)])
            assertEquals(cues[i].start, row.getInt(2))
            assertEquals(cues[i].end, row.getInt(3))
        }
        val timeline = CueTimeline(cues, 0)
        val delayMs = case.optInt("delayMs", 0)
        val checks = case.getJSONArray("checks")
        val observations = JSONArray()
        for (i in 0 until checks.length()) {
            val check = checks.getJSONObject(i)
            val at = check.getInt("at")
            timeline.seek(check.getInt("from"))
            assertEquals("${case.getString("id")} at ${at}ms", CueAdvance.CONTINUE,
                timeline.advance(at, trackEnded = false))
            observations.put(JSONObject().put("from", timeline.index).put("at", at).put("delayMs", delayMs))
        }
        return JSONObject().put("rows", rows).put("samples", observations)
    }

    private fun JSONObject.nullableString(key: String): String? =
        if (get(key) === JSONObject.NULL) null else getString(key)
}
