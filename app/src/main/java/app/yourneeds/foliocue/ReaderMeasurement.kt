package app.yourneeds.foliocue

import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONObject

/** Times are cumulative from the open action. Persistence runs away from the reader thread. */
internal class ReaderMeasurement private constructor(
    private val context: Context, private val title: String, private val source: String,
    private val started: Long, private val wallTime: Long,
) {
    private val key = UUID.randomUUID().toString()
    private val events = linkedMapOf<String, Long>()
    private var chapter: Int? = null
    private var cueCount: Int? = null
    private var largestSampledHeap = 0L

    @Synchronized fun enterChapter(index: Int): ReaderMeasurement? {
        if (chapter == null) {
            chapter = index
            mark("reader")
        }
        return takeIf { chapter == index }
    }

    @Synchronized fun cuesReady(count: Int) {
        cueCount = count
        mark("cues")
    }

    @Synchronized fun mark(stage: String) {
        if (stage in events) return
        events[stage] = SystemClock.elapsedRealtime() - started
        val runtime = Runtime.getRuntime()
        largestSampledHeap = maxOf(largestSampledHeap, runtime.totalMemory() - runtime.freeMemory())
        val snapshot = JSONObject().put("time", wallTime).put("title", title).put("source", source)
            .put("chapter", chapter?.plus(1)).put("cueCount", cueCount)
            .put("heap", largestSampledHeap)
            .put("events", JSONObject(events.toMap())).toString()
        writer.execute {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val entries = prefs.all
            val edit = prefs.edit().putString(key, snapshot)
            if (key !in entries && entries.size >= MAX_RUNS) {
                val oldest = entries.minByOrNull { (_, value) -> JSONObject(value as String).getLong("time") }
                if (oldest != null) edit.remove(oldest.key)
            }
            edit.apply()
        }
    }

    companion object {
        private const val PREFS = "reader-measurements"
        private const val MAX_RUNS = 20
        private val writer by lazy { Executors.newSingleThreadExecutor() }
        fun begin(context: Context, mode: Mode?, title: String, source: String): ReaderMeasurement? {
            if (!BuildConfig.READER_METRICS || mode != Mode.Follow) return null
            val started = SystemClock.elapsedRealtime()
            return ReaderMeasurement(context.applicationContext, title, source, started,
                System.currentTimeMillis()).also { it.mark("open") }
        }

        fun report(context: Context): String {
            val runs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.values
                .map { JSONObject(it as String) }.sortedByDescending { it.getLong("time") }
            if (runs.isEmpty()) return context.getString(R.string.measurement_empty)
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
            return buildString {
                appendLine("Audilege · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine(context.getString(R.string.measurement_legend))
                for (run in runs) {
                    appendLine()
                    appendLine("${date.format(Date(run.getLong("time")))} · ${run.getString("title")} · ${run.getString("source")}")
                    if (run.has("chapter")) appendLine(context.getString(R.string.measurement_chapter, run.getInt("chapter")))
                    if (run.has("heap")) appendLine(context.getString(R.string.measurement_heap,
                        run.getLong("heap") / (1024.0 * 1024.0)))
                    val events = run.getJSONObject("events")
                    for ((key, label) in listOf(
                        "publication" to R.string.measurement_publication, "reader" to R.string.measurement_reader,
                        "xhtml" to R.string.measurement_xhtml, "cues" to R.string.measurement_cues,
                        "document" to R.string.measurement_document,
                        "draw" to R.string.measurement_draw, "mark" to R.string.measurement_mark,
                        "error" to R.string.measurement_error,
                    )) {
                        if (events.has(key)) {
                            append("${events.getLong(key)} ms · ${context.getString(label)}")
                            if (key == "cues") append(" (${run.optInt("cueCount")})")
                            appendLine()
                        }
                    }
                }
            }.trimEnd()
        }
    }
}
