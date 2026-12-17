package app.yourneeds.foliocue

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Ordinals are stored in reader preferences. Append new choices after System.
internal enum class Accent(val label: Int, val dark: Long, val light: Long) {
    Teal(R.string.teal, 0xFF006264, 0xFF7EDBD7),
    Clay(R.string.clay, 0xFF8F4131, 0xFFFFB49E),
    Iris(R.string.iris, 0xFF594193, 0xFFCAB6FF),
    System(R.string.system, 0xFF006264, 0xFF7EDBD7),
    Blue(R.string.accent_blue, 0xFF205DA4, 0xFF96C5FF),
    Mint(R.string.accent_mint, 0xFF076749, 0xFF82E0B8),
    Apricot(R.string.accent_apricot, 0xFF984609, 0xFFFFB779),
    Berry(R.string.accent_berry, 0xFF953969, 0xFFFFA9D0);

    fun color(night: Boolean) = Color(if (night) light else dark)
}

internal fun mediaColor(category: String, mode: Mode?): Accent? = when (category) {
    "audilege" -> Accent.Iris
    "audio" -> Accent.Blue
    "ebook" -> Accent.Mint
    "podcast" -> Accent.Apricot
    else -> when (mode) {
        Mode.Follow -> Accent.Iris
        Mode.Listen -> Accent.Blue
        Mode.Read -> Accent.Mint
        null -> null
    }
}

internal fun contrastingInk(color: Color) = if (color.luminance() > .179f) Color.Black else Color.White

// Keep small labels legible, including on paper themes and on a surface tinted by artwork.
internal fun readableAccent(seed: Color, surface: Color): Color {
    val bg = surface.luminance()
    fun contrast(color: Color): Float {
        val fg = color.luminance()
        return (maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f)
    }
    if (contrast(seed) >= 4.5f) return seed
    val ink = contrastingInk(surface)
    for (step in 1..9) {
        val next = lerp(seed, ink, step / 10f)
        if (contrast(next) >= 4.5f) return next
    }
    return ink
}

@Composable
internal fun mediaAccent(category: String, mode: Mode? = null): Color {
    val colors = MaterialTheme.colorScheme
    val accent = mediaColor(category, mode) ?: return colors.primary
    return remember(accent, colors) {
        readableAccent(accent.color(colors.surface.luminance() < .25f), colors.surfaceContainerHigh)
    }
}

@Composable
internal fun mediaTint(category: String, mode: Mode? = null): Color =
    lerp(MaterialTheme.colorScheme.surface, mediaAccent(category, mode), .12f)

@Composable
internal fun <T> watchPreference(prefs: SharedPreferences, keys: Set<String>, read: () -> T): T {
    val currentRead by rememberUpdatedState(read)
    var value by remember(prefs, keys) { mutableStateOf(read()) }
    DisposableEffect(prefs, keys) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in keys) value = currentRead()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value = currentRead()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

// Scale an artwork color in sRGB so a dark navy yields a light blue, rather than a grey.
internal fun artworkAccent(image: Color, night: Boolean): Color {
    val bottom = minOf(image.red, image.green, image.blue)
    val span = maxOf(image.red, image.green, image.blue) - bottom
    if (span < .02f) return image
    val peak = if (night) .99f else .62f
    val saturation = (span / (bottom + span)).coerceIn(.25f, if (night) .47f else .86f)
    fun channel(value: Float) = peak * (1f - saturation + saturation * (value - bottom) / span)
    return Color(channel(image.red), channel(image.green), channel(image.blue))
}

internal fun neutralScheme(night: Boolean, seed: Color, surface: Color, ink: Color): ColorScheme {
    val base = if (night) darkColorScheme() else lightColorScheme()
    val variant = lerp(surface, ink, if (night) .105f else .075f)
    val accent = readableAccent(seed, variant)
    val subtleInk = readableAccent(lerp(ink, surface, .24f), variant)
    val container = lerp(surface, accent, if (night) .18f else .12f)
    val onAccent = contrastingInk(accent)
    val secondary = readableAccent(lerp(accent, Accent.Iris.color(night), .4f), variant)
    val tertiary = readableAccent(Accent.Apricot.color(night), variant)
    return base.copy(
        primary = accent, onPrimary = onAccent, primaryContainer = container, onPrimaryContainer = ink,
        secondary = secondary, onSecondary = contrastingInk(secondary), secondaryContainer = container, onSecondaryContainer = ink,
        tertiary = tertiary, onTertiary = contrastingInk(tertiary), tertiaryContainer = lerp(surface, tertiary, .15f), onTertiaryContainer = ink,
        background = surface, onBackground = ink, surface = surface, onSurface = ink,
        surfaceVariant = variant, onSurfaceVariant = subtleInk, surfaceTint = accent,
        surfaceContainerLowest = if (night) Color(0xFF101216) else Color.White,
        surfaceContainerLow = lerp(surface, ink, .033f), surfaceContainer = lerp(surface, ink, .063f),
        surfaceContainerHigh = variant, surfaceContainerHighest = lerp(surface, ink, .13f),
        outline = lerp(ink, surface, .43f), outlineVariant = lerp(surface, ink, .18f),
    )
}

@Composable
internal fun chosenAccent(accent: Accent, night: Boolean): Color {
    val context = LocalContext.current
    return if (accent == Accent.System && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (night) dynamicDarkColorScheme(context).primary else dynamicLightColorScheme(context).primary
    } else accent.color(night)
}

@Composable
internal fun appearanceColors(paper: Paper, accent: Accent): ColorScheme {
    val night = paper == Paper.Night
    val seed = chosenAccent(accent, night)
    return remember(paper, seed) { neutralScheme(night, seed, Color(paper.bg), Color(paper.ink)) }
}

@Composable
internal fun appAppearanceColors(accent: Accent): ColorScheme {
    val prefs = LocalContext.current.getSharedPreferences("reader", Context.MODE_PRIVATE)
    val mode = watchPreference(prefs, setOf("appTheme")) { prefs.getInt("appTheme", 0) }
    val systemNight = isSystemInDarkTheme()
    val night = when (mode) { 1 -> false; 2 -> true; else -> systemNight }
    val seed = chosenAccent(accent, night)
    return remember(night, seed) {
        neutralScheme(night, seed, if (night) Color(0xFF15181E) else Color(0xFFFAFAFC),
            if (night) Color(0xFFF4F4F7) else Color(0xFF1E222B))
    }
}

/** Select a recognisable hue while ignoring transparent borders, type and incidental saturated pixels. */
private val artworkColors = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Bitmap, Color>())

private fun artworkColor(bitmap: Bitmap): Color? {
    val votes = DoubleArray(18)
    val sums = Array(18) { DoubleArray(3) }
    val hsv = FloatArray(3)
    val sample = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
    try {
        val pixels = IntArray(32 * 32)
        sample.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        for (pixel in pixels) {
            if (android.graphics.Color.alpha(pixel) < 180) continue
            android.graphics.Color.colorToHSV(pixel, hsv)
            if (hsv[1] < 0.19f || hsv[2] !in 0.17f..0.97f) continue
            val bucket = ((hsv[0] + 10f) / 20f).toInt() % votes.size
            val weight = (0.25 + hsv[1]) * (0.65 + hsv[2] * 0.35)
            votes[bucket] += weight
            sums[bucket][0] += android.graphics.Color.red(pixel) * weight
            sums[bucket][1] += android.graphics.Color.green(pixel) * weight
            sums[bucket][2] += android.graphics.Color.blue(pixel) * weight
        }
        val best = votes.indices.maxBy { votes[it] }
        if (votes[best] < 15.0) return null
        val channels = sums[best].map { (it / votes[best]).toInt().coerceIn(0, 255) }
        return Color(channels[0], channels[1], channels[2])
    } finally {
        if (sample !== bitmap) sample.recycle()
    }
}

@Composable
internal fun CoverTheme(covers: CoverStore, key: String, load: () -> InputStream?, content: @Composable () -> Unit) =
    CoverTheme(covers, key, listOf(load), content)

@Composable
internal fun CoverTheme(covers: CoverStore, key: String, sources: List<() -> InputStream?>, content: @Composable () -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("reader", Context.MODE_PRIVATE)
    val enabled = watchPreference(prefs, setOf("coverAccent")) { prefs.getBoolean("coverAccent", true) }
    val colors = LocalContext.current.getSharedPreferences("artwork-colors", Context.MODE_PRIVATE)
    val colorKey = remember(key) { keyOf(key) }
    val currentSources by rememberUpdatedState(sources)
    val source by key(enabled, covers, key) {
        produceState(if (!enabled) null else covers.cached(key)?.let(artworkColors::get)
            ?: if (colors.contains(colorKey)) Color(colors.getInt(colorKey,0)) else null) {
          if (enabled && value == null) {
            val bitmap = covers.get(key, currentSources)
            if (bitmap != null) value = artworkColors[bitmap] ?: withContext(Dispatchers.Default) {
                artworkColor(bitmap)?.also {
                    artworkColors[bitmap] = it
                    colors.edit().putInt(colorKey,it.toArgb()).apply()
                }
            }
          }
        }
    }
    val palette = MaterialTheme.colorScheme
    val imageColor = source
    val result = remember(enabled, imageColor, palette) {
        if (!enabled || imageColor == null) return@remember palette
        val night = palette.background.luminance() < 0.25f
        val accent = artworkAccent(imageColor, night)
        neutralScheme(night, accent, lerp(palette.background, imageColor, if (night) 0.18f else 0.10f), palette.onBackground)
    }
    MaterialTheme(colorScheme = result, content = content)
}
