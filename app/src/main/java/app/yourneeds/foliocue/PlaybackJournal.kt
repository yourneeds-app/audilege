package app.yourneeds.foliocue

import android.content.SharedPreferences
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal enum class AudioCheckpoint(val label: Int) {
    Jump(R.string.audio_before_jump), Timer(R.string.audio_timer), Output(R.string.audio_output_change)
}

internal data class PlaybackPoint(val chapter: Int, val elapsedMs: Int, val at: Long, val reason: AudioCheckpoint)

/** Listening positions belong to an edition, while episode preferences belong to their subscription. */
internal class PlaybackJournal(private val prefs: SharedPreferences, file: File, online: OnlineBook?) {
    private val edition = keyOf(file.absolutePath)
    private val storedShow = prefs.getString("podcast.$edition", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    val podcast = online?.detail?.podcast == true || storedShow != null
    private val show = online?.detail?.podcastCover?.subscriptionId?.toString()
        ?: storedShow?.podcastCover()?.subscriptionId?.toString()
        ?: storedShow?.optString("key")?.takeIf(String::isNotBlank)
        ?: storedShow?.optString("show")?.takeIf(String::isNotBlank)
    private val preferenceKey = if (podcast && show != null) "show." + keyOf(file.absoluteFile.parent.orEmpty() + "/" + show) else "title.$edition"

    var rate: Float
        get() = prefs.getFloat("rate.$preferenceKey", prefs.getFloat("speed", 1f)).coerceIn(.75f, 2f)
        set(value) { prefs.edit().putFloat("rate.$preferenceKey", value.coerceIn(.75f, 2f)).apply() }

    var introSeconds: Int
        get() = if (podcast) prefs.getInt("intro.$preferenceKey", 0).coerceIn(0, 180) else 0
        set(value) { prefs.edit().putInt("intro.$preferenceKey", value.coerceIn(0, 180)).apply() }

    fun history(): List<PlaybackPoint> {
        val saved = runCatching { JSONArray(prefs.getString("history.$edition", null) ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until saved.length()).mapNotNull { i ->
            val row = saved.optJSONObject(i) ?: return@mapNotNull null
            val reason = AudioCheckpoint.entries.firstOrNull { it.name == row.optString("reason") } ?: return@mapNotNull null
            PlaybackPoint(row.optInt("chapter", -1), row.optInt("ms", -1), row.optLong("at"), reason)
                .takeIf { it.chapter >= 0 && it.elapsedMs >= 0 }
        }
    }

    fun record(chapter: Int, elapsedMs: Int, reason: AudioCheckpoint) {
        val points = history().toMutableList()
        val last = points.firstOrNull()
        if (last?.chapter == chapter && last.reason == reason && kotlin.math.abs(last.elapsedMs - elapsedMs) < 1000) return
        points.add(0, PlaybackPoint(chapter, elapsedMs, System.currentTimeMillis(), reason))
        val json = JSONArray()
        points.take(40).forEach {
            json.put(JSONObject().put("chapter", it.chapter).put("ms", it.elapsedMs).put("at", it.at).put("reason", it.reason.name))
        }
        prefs.edit().putString("history.$edition", json.toString()).apply()
    }
}
