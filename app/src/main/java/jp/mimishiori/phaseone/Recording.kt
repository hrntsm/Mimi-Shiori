package jp.mimishiori.phaseone

import org.json.JSONObject
import java.io.File

private const val TITLE_FILE = "title.txt"

internal data class SubtitleRow(
    val id: Int,
    val startSample: Long,
    val endSample: Long,
    val text: String,
)

internal fun List<SubtitleRow>.indexAtSample(sample: Long): Int =
    indexOfLast { sample in it.startSample until it.endSample }

internal data class RecordingEntry(
    val id: String,
    val source: String,
    val durationMs: Long,
    val translationCount: Int,
    val title: String = "",
) {
    val startedAtMs: Long? get() = id.substringBefore('-').toLongOrNull()
}

internal data class RecordingDraft(val id: String, val title: String = "")

internal data class SavedRecording(
    val audio: File,
    val entry: RecordingEntry,
    val english: List<SubtitleRow>,
    val japanese: List<SubtitleRow>,
    val translate: Boolean,
) {
    val durationMs: Long get() = entry.durationMs
}

internal fun readRecording(directory: File): SavedRecording? {
    val audio = File(directory, "audio.wav")
    if (audio.length() <= 44) return null
    val english = linkedMapOf<Int, SubtitleRow>()
    val japanese = mutableListOf<SubtitleRow>()
    var samples = 0L
    var translate = false
    var source = ""
    return runCatching {
        File(directory, "events.jsonl").forEachLine { line ->
            val event = JSONObject(line)
            when (event.getString("event")) {
                "run" -> {
                    source = event.optString("source")
                    translate = event.optBoolean("mt_requested")
                }
                "asr_final" -> {
                    val id = event.getInt("id")
                    english[id] = SubtitleRow(id, event.getLong("start"), event.getLong("end"), event.getString("en"))
                }
                "mt_final" -> {
                    val id = event.getInt("id")
                    english[id]?.let { source ->
                        japanese += SubtitleRow(id, event.optLong("start", source.startSample),
                            event.optLong("end", source.endSample), event.getString("ja"))
                    }
                }
                "end" -> if (!event.getBoolean("recording_error")) samples = event.getLong("written_samples")
            }
        }
        if (samples <= 0) return@runCatching null
        val translations = japanese.filter { it.startSample in 0 until samples }
        val title = runCatching { File(directory, TITLE_FILE).readText().trim() }.getOrDefault("")
        val entry = RecordingEntry(directory.name, source, playbackMs(samples), translations.size, title)
        SavedRecording(audio, entry, english.values.filter { it.startSample in 0 until samples }, translations, translate)
    }.getOrNull()
}

internal fun writeRecordingTitle(directory: File, title: String) {
    File(directory, TITLE_FILE).writeText(title)
}

internal fun playbackMs(sample: Long): Long = sample * 1_000L / SAMPLE_RATE
