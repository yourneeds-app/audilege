package app.yourneeds.foliocue

internal data class ListeningWindow(val paths: List<String>, val chapters: Map<Int, List<Cue>>)

/** Count media time across chapter boundaries, including chapters that share a single file. */
internal fun listeningWindow(chapter: Int, cueIndex: Int, position: Int, horizon: Long, count: Int,
    load: (Int) -> List<Cue>): ListeningWindow {
    val paths = mutableListOf<String>()
    val chapters = mutableMapOf<Int, List<Cue>>()
    var left = horizon
    for (number in chapter until minOf(count, chapter + 64)) {
        val cues = load(number)
        chapters[number] = cues
        val first = if (number == chapter) cueIndex else 0
        for (i in first until cues.size) {
            val cue = cues[i]
            if (paths.lastOrNull() != cue.audio) paths += cue.audio
            val next = cues.getOrNull(i + 1)
            val end = if (next != null && next.audio == cue.audio && next.start >= cue.start) next.start else cue.end
            val start = if (number == chapter && i == first) maxOf(cue.start, position) else cue.start
            left -= (end.toLong() - start).coerceAtLeast(0)
            if (left <= 0) return ListeningWindow(paths, chapters)
        }
    }
    return ListeningWindow(paths, chapters)
}
