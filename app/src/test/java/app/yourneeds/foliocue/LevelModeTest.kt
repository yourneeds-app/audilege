package app.yourneeds.foliocue

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class LevelModeTest {
    private val values = mutableMapOf<String, Any>()
    private val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        when (method.name) {
            "getString" -> (values[args[0]] ?: args[1]) as String?
            "edit" -> editor()
            else -> error("Unexpected preference operation: ${method.name}")
        }
    } as SharedPreferences

    private fun editor(): SharedPreferences.Editor {
        val changes = mutableMapOf<String, Any>()
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { editor, method, args ->
            when (method.name) {
                "putString" -> { changes[args[0] as String] = args[1] as String; editor }
                "apply" -> { values.putAll(changes); null }
                else -> error("Unexpected editor operation: ${method.name}")
            }
        } as SharedPreferences.Editor
    }

    @Test fun upgradeAndInvalidSettingsAreOffWithoutRewritingPreferences() {
        assertEquals(LevelMode.Off, LevelMode.read(prefs))
        assertEquals(0, values.size)
        for (invalid in listOf("", "Balanced", "future", 2)) {
            values[LevelMode.KEY] = invalid
            assertEquals(LevelMode.Off, LevelMode.read(prefs))
            assertEquals(mapOf(LevelMode.KEY to invalid), values)
        }
    }

    @Test fun stableModeIdsKeepToneAndPlaybackStateUntouched() {
        val existing = mapOf(AudiobookTone.KEY to "-3,3,1", "chapter" to 119, "positionMs" to 110740L)
        values.putAll(existing)
        for ((mode, id) in listOf(LevelMode.Gentle to "gentle", LevelMode.Balanced to "balanced",
            LevelMode.Night to "night", LevelMode.Off to "off")) {
            mode.save(prefs)
            assertEquals(existing + ("audiobookLevelMode" to id), values)
            assertEquals(mode, LevelMode.read(prefs))
            assertEquals(AudiobookTone.Clear, AudiobookTone.read(prefs))
        }
    }

    @Test fun changingToneDoesNotResetLeveling() {
        LevelMode.Night.save(prefs)
        AudiobookTone.Warm.save(prefs)
        AudiobookTone.Off.save(prefs)
        assertEquals(LevelMode.Night, LevelMode.read(prefs))
    }
}
