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
    val englishCount: Int,
    val translationCount: Int,
    val stage: ProcessingStage,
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
    val stage: ProcessingStage,
) {
    val durationMs: Long get() = entry.durationMs
}

internal fun readRecording(directory: File): SavedRecording? {
    val audio = File(directory, "audio.wav")
    if (audio.length() <= 44) return null
    val english = linkedMapOf<Int, SubtitleRow>()
    val japanese = mutableListOf<SubtitleRow>()
    var samples = 0L
    var translateRequested = false
    var source = ""
    var requestedStage: ProcessingStage? = null
    var actualStage: ProcessingStage? = null
    return runCatching {
        File(directory, "events.jsonl").forEachLine { line ->
            val event = JSONObject(line)
            when (event.getString("event")) {
                "run" -> {
                    source = event.optString("source")
                    translateRequested = event.optBoolean("mt_requested")
                    val requestedAsr = event.optString("asr_requested")
                    requestedStage = event.optString("processing_stage").stageOrNull()
                        ?: when {
                            requestedAsr == Asr.NONE.name -> ProcessingStage.RECORD_ONLY
                            requestedAsr.isNotEmpty() ->
                                if (translateRequested) ProcessingStage.TRANSLATE else ProcessingStage.ENGLISH_ONLY
                            translateRequested -> ProcessingStage.TRANSLATE
                            else -> null
                        }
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
                "end" -> {
                    if (!event.getBoolean("recording_error")) samples = event.getLong("written_samples")
                    actualStage = event.optString("stage").stageOrNull()
                }
            }
        }
        if (samples <= 0) return@runCatching null
        val translations = japanese.filter { it.startSample in 0 until samples }
        val englishRows = english.values.filter { it.startSample in 0 until samples }
        val stage = actualStage ?: requestedStage ?: when {
            translations.isNotEmpty() || translateRequested -> ProcessingStage.TRANSLATE
            englishRows.isNotEmpty() -> ProcessingStage.ENGLISH_ONLY
            else -> ProcessingStage.RECORD_ONLY
        }
        val title = runCatching { File(directory, TITLE_FILE).readText().trim() }.getOrDefault("")
        val entry = RecordingEntry(directory.name, source, playbackMs(samples), englishRows.size, translations.size, stage, title)
        SavedRecording(audio, entry, englishRows, translations, stage)
    }.getOrNull()
}

private fun String.stageOrNull(): ProcessingStage? =
    ProcessingStage.entries.firstOrNull { it.name == this }

internal fun writeRecordingTitle(directory: File, title: String) {
    File(directory, TITLE_FILE).writeText(title)
}

internal fun playbackMs(sample: Long): Long = sample * 1_000L / SAMPLE_RATE
