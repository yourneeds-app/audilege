package app.yourneeds.foliocue

import org.json.JSONArray
import org.json.JSONObject
private const val MIN_TRACK_TAIL_MS = 250
private const val MAX_TRACK_TAIL_MS = 15_000

internal enum class CueAdvance { CONTINUE, NEXT_TRACK, SEEK, FINISHED }

/** Sent once per chapter. The native player and JavaScript use the same cue order and integer milliseconds. */
internal fun encodeReadAlongTimeline(cues: List<Cue>): String {
    val tracks = mutableMapOf<String, Int>()
    val rows = JSONArray()
    for (cue in cues) {
        val track = tracks.getOrPut(cue.audio) { tracks.size }
        rows.put(JSONArray().put(cue.fragment ?: JSONObject.NULL).put(track).put(cue.start).put(cue.end))
    }
    return rows.toString()
}

internal class CueTimeline(private val cues: List<Cue>, restoredIndex: Int) {
    var index: Int = restoredIndex.coerceIn(cues.indices)
        private set
    val cue: Cue get() = cues[index]

    fun seek(index: Int) { this.index = index.coerceIn(cues.indices) }

    /** A short unmarked tail may still contain narration. Preserve explicit clip jumps. */
    fun lastUniqueAudioCue(): Int? {
        var last = index
        while (last < cues.lastIndex && continuous(last, last + 1)) last++
        if (cues.drop(last + 1).any { it.audio == cue.audio }) return null
        return last
    }

    fun unmarkedTrackTail(durationMs: Int): Int? {
        val last = lastUniqueAudioCue() ?: return null
        return last.takeIf { usableTrackTail(cues[last].end, durationMs) }
    }

    fun advance(positionMs: Int, trackEnded: Boolean, waitForTrackEndAt: Int? = null): CueAdvance {
        while (trackEnded || positionMs >= visibleEnd(index)) {
            if (!trackEnded && index == waitForTrackEndAt) return CueAdvance.CONTINUE
            val previous = cue
            if (index == cues.lastIndex) return CueAdvance.FINISHED
            index++
            if (cue.audio != previous.audio) return CueAdvance.NEXT_TRACK
            if (cue.start < previous.start) return CueAdvance.SEEK
        }
        return CueAdvance.CONTINUE
    }

    private fun visibleEnd(at: Int): Int {
        val clip = cues[at]
        val next = cues.getOrNull(at + 1)
        // Some EPUBs overlap adjacent words. Once the next word starts it owns the highlight.
        if (next != null && next.audio == clip.audio && next.start >= clip.start) {
            return minOf(clip.end, next.start)
        }
        return clip.end
    }

    private fun continuous(from: Int, to: Int): Boolean =
        cues[from].audio == cues[to].audio && cues[to].start >= cues[from].start
}

internal fun usableTrackTail(clipEnd: Int, duration: Int) = duration.toLong() - clipEnd in
    MIN_TRACK_TAIL_MS.toLong()..MAX_TRACK_TAIL_MS.toLong()
