package jp.mimishiori.phaseone

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

internal const val MT_GROUP_WAIT_MS = 3_500L
internal const val MT_GROUP_MAX_ROWS = 3
private const val MT_GROUP_MAX_CHARS = 240
private const val MIN_SENTENCE_CHARS = 40
private const val GROUP_GAP_SAMPLES = SAMPLE_RATE * 3 / 2

internal class TranslationGroups(private val input: ReceiveChannel<Caption>) {
    private var carry: Caption? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun next(): List<Caption>? {
        val first = carry.also { carry = null } ?: input.receiveCatching().getOrNull() ?: return null
        val group = mutableListOf(first)
        var length = first.segment.english.length
        while (group.size < MT_GROUP_MAX_ROWS && length < MT_GROUP_MAX_CHARS) {
            val previous = group.last()
            val text = previous.segment.english.trimEnd('"', '\'', '”', '’', ')')
            if (length >= MIN_SENTENCE_CHARS && text.lastOrNull() in listOf('.', '!', '?')) break
            val candidate = select<Caption?> {
                input.onReceiveCatching { it.getOrNull() }
                onTimeout(MT_GROUP_WAIT_MS) { null }
            } ?: break
            val combined = length + 1 + candidate.segment.english.length
            if (combined > MT_GROUP_MAX_CHARS ||
                candidate.segment.startSample - previous.segment.endSample > GROUP_GAP_SAMPLES) {
                carry = candidate
                break
            }
            group += candidate
            length = combined
        }
        return group
    }
}
