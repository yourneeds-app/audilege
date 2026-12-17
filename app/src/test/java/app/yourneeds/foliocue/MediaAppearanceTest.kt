package app.yourneeds.foliocue

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class MediaAppearanceTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
    }

    @Test fun previousAccentPreferencesKeepTheirMeaning() {
        assertEquals(listOf(Accent.Teal, Accent.Clay, Accent.Iris, Accent.System), Accent.entries.take(4))
        assertEquals(8, Accent.entries.size)
    }

    @Test fun mediaKeepTheirColorWhenListeningOrReading() {
        val categories = listOf("audilege", "audio", "ebook", "podcast")
        val expected = listOf(Accent.Iris, Accent.Blue, Accent.Mint, Accent.Apricot)
        for (mode in Mode.entries) assertEquals(expected, categories.map { mediaColor(it, mode) })
        assertEquals(Accent.Iris, mediaColor("", Mode.Follow))
        assertEquals(Accent.Blue, mediaColor("", Mode.Listen))
        assertEquals(Accent.Mint, mediaColor("", Mode.Read))
        assertNull(mediaColor("", null))
    }

    @Test fun smallTextHasContrastOnPaperButtonsAndRaisedCards() {
        for (paper in Paper.entries) for (choice in Accent.entries) {
            val ink = Color(paper.ink)
            val colors = neutralScheme(paper == Paper.Night, choice.color(paper == Paper.Night), Color(paper.bg), ink)
            for (background in listOf(colors.surface, colors.surfaceContainerLow, colors.surfaceContainerHigh)) {
                for (foreground in listOf(colors.primary, colors.secondary, colors.tertiary, colors.onSurfaceVariant)) {
                    assertTrue("$paper $choice $foreground on $background", contrast(foreground, background) >= 4.5f)
                }
            }
            assertTrue(contrast(colors.primary, colors.onPrimary) >= 4.5f)
            assertTrue(contrast(colors.primaryContainer, colors.onPrimaryContainer) >= 4.5f)
        }
    }

    @Test fun artworkKeepsHueAndLegibleInkEvenAtTheExtremes() {
        val navy = artworkAccent(Color(0xFF112949), true)
        assertTrue(navy.blue > navy.green && navy.green > navy.red && navy.blue - navy.red > .3f)
        for (i in 0..255) {
            val grey = Color(i, i, i)
            assertTrue(contrast(contrastingInk(grey), grey) >= 4.5f)
            assertTrue(contrast(readableAccent(grey, grey), grey) >= 4.5f)
        }
    }

    @Test fun phoneTabletAndLargeTextUsePredictableColumnCounts() {
        assertEquals(2, shelfColumns(320.dp, 1f))
        assertEquals(3, shelfColumns(411.dp, 1f))
        assertEquals(2, shelfColumns(411.dp, 1.5f))
        assertEquals(5, shelfColumns(800.dp, 1f))
        assertTrue(shelfColumns(800.dp, 1.5f) < shelfColumns(800.dp, 1f))
    }

    @Test fun onlyRowsWithPortraitArtReserveExtraHeightIncludingIncompleteRows() {
        val squares = listOf(true, true, true, true, false, true, false)
        val rows = squares.indices.map { mixedCoverRow(it, 3, squares.size, squares::get) }
        assertEquals(listOf(false, false, false, true, true, true, true), rows)
        val paired = ShelfItem("pair", "Test", "", { null }, {}, category = "audilege")
        assertTrue(paired.copy(shelfMode = Mode.Listen).squareCover())
        assertFalse(paired.copy(shelfMode = Mode.Read).squareCover())
        assertTrue(paired.copy(category = "podcast").squareCover())
    }
}
