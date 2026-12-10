package jp.mimishiori.phaseone

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 共有ダイアログで選ぶ、一回の録音から生成できるファイル。
 * 録音の処理段階と確定字幕の有無に応じて、生成できるものだけを使う。
 */
internal enum class ShareItem(val label: String, val suffix: String, val mimeType: String) {
    AUDIO("元音声WAV", ".wav", "audio/wav"),
    ENGLISH_MARKDOWN("英語 Markdown", "_en.md", "text/markdown"),
    JAPANESE_MARKDOWN("日本語 Markdown", "_ja.md", "text/markdown"),
    ENGLISH_SRT("英語 SRT", "_en.srt", "application/x-subrip"),
    JAPANESE_SRT("日本語 SRT", "_ja.srt", "application/x-subrip");

    fun isAvailable(entry: RecordingEntry): Boolean = when (this) {
        AUDIO -> true
        ENGLISH_MARKDOWN, ENGLISH_SRT ->
            entry.englishCount > 0 && entry.stage != ProcessingStage.RECORD_ONLY
        JAPANESE_MARKDOWN, JAPANESE_SRT -> entry.translationCount > 0
    }

    companion object {
        fun available(entry: RecordingEntry): List<ShareItem> = entries.filter { it.isAvailable(entry) }
    }
}

/** 共有ファイルの見出しや名前に使う録音名。未設定なら録音日時を使う。 */
internal fun recordingLabel(entry: RecordingEntry): String =
    entry.title.trim().ifEmpty {
        entry.startedAtMs
            ?.let { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(it)) }
            ?: "日時不明"
    }

/** 共有先のOSやメール添付で扱いやすいファイル名に整える。 */
internal fun shareBaseName(entry: RecordingEntry): String {
    val sanitized = recordingLabel(entry)
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_")
        .replace(Regex("\\s+"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '.')
        .take(80)
    return sanitized.ifEmpty { "recording" }
}

/** 時刻を持たないMarkdown。録音名を見出しにし、確定字幕を改行で連結する。 */
internal fun markdownTranscript(title: String, rows: List<SubtitleRow>): String =
    "# $title\n\n" + rows.sortedBy { it.startSample }.joinToString("\n") { it.text.trim() } + "\n"

/** 確定字幕だけを、元音声の区間を時刻にしたSRTにする。 */
internal fun srtTranscript(rows: List<SubtitleRow>): String =
    rows.sortedBy { it.startSample }.mapIndexed { index, row ->
        "${index + 1}\n${srtTime(row.startSample)} --> ${srtTime(row.endSample)}\n${row.text.trim()}\n"
    }.joinToString("\n")

internal fun srtTime(sample: Long): String {
    val totalMs = sample * 1_000L / SAMPLE_RATE
    val millis = totalMs % 1_000
    val seconds = totalMs / 1_000 % 60
    val minutes = totalMs / 60_000 % 60
    val hours = totalMs / 3_600_000
    return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
}

/**
 * 選択した項目をキャッシュ配下に生成する。
 * 前回の一時ファイルは共有のたびに削除し、共有先へ古い内容を渡さない。
 */
internal fun writeShareFiles(cacheDir: File, recording: SavedRecording, items: Collection<ShareItem>): List<File> {
    val directory = File(cacheDir, "share")
    if (directory.exists() && !directory.deleteRecursively()) error("共有用の一時ファイルを削除できません")
    check(directory.mkdirs()) { "共有用の一時ファイルを作成できません" }
    val base = shareBaseName(recording.entry)
    val title = recordingLabel(recording.entry)
    return items.map { item ->
        val file = File(directory, base + item.suffix)
        when (item) {
            ShareItem.AUDIO -> recording.audio.copyTo(file)
            ShareItem.ENGLISH_MARKDOWN -> file.writeText(markdownTranscript(title, recording.english))
            ShareItem.JAPANESE_MARKDOWN -> file.writeText(markdownTranscript(title, recording.japanese))
            ShareItem.ENGLISH_SRT -> file.writeText(srtTranscript(recording.english))
            ShareItem.JAPANESE_SRT -> file.writeText(srtTranscript(recording.japanese))
        }
        file
    }
}
