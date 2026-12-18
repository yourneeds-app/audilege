package app.yourneeds.foliocue

import android.content.SharedPreferences

/** Loudness correction is independent of tone, listening position and output device. */
internal enum class LevelMode(private val id: String) {
    Off("off"),
    Gentle("gentle"),
    Balanced("balanced"),
    Night("night");

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString(KEY, id).apply()
    }

    companion object {
        const val KEY = "audiobookLevelMode"

        fun read(prefs: SharedPreferences): LevelMode {
            val value = try {
                prefs.getString(KEY, null)
            } catch (_: ClassCastException) {
                null
            }
            return entries.firstOrNull { it.id == value } ?: Off
        }
    }
}
