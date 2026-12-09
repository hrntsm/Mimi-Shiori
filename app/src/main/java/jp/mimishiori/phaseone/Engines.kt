package jp.mimishiori.phaseone

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import ai.moonshine.voice.TranscriptEvent
import java.io.File
import kotlin.math.roundToLong

internal data class FinalSegment(val startSample: Long, val endSample: Long, val english: String)

internal interface SttEngine : AutoCloseable {
    fun acceptAudio(frame: PcmFrame): List<FinalSegment>
    fun finish(): List<FinalSegment>
    fun reset(nextSample: Long)
    fun abort() {}
}

internal data class TranslationPair(val english: String, val japanese: String)
internal data class TranslationRequest(val english: String, val history: List<TranslationPair>)

internal interface TranslatorEngine : AutoCloseable {
    fun translate(request: TranslationRequest, budgetMs: Long = 0): String?
    fun abort()
}

internal object Native {
    init { System.loadLibrary("mimi") }
    external fun openWhisper(model: String, vadPath: String): Long
    external fun vad(handle: Long, pcm: ShortArray): Float
    external fun resetVad(handle: Long)
    external fun transcribe(handle: Long, pcm: ShortArray, threads: Int): ByteArray?
    external fun abortWhisper(handle: Long)
    external fun closeWhisper(handle: Long)
    external fun openPlamo(path: String, threads: Int): Long
    external fun tokenCount(handle: Long, text: ByteArray): Int
    external fun translate(handle: Long, input: ByteArray, budgetMs: Long): ByteArray?
    external fun abortPlamo(handle: Long)
    external fun closePlamo(handle: Long)
}

internal class MoonshineEngine(directory: File) : SttEngine {
    private val engine = Transcriber(listOf(
        TranscriberOption("vad_max_segment_duration", "7.968"),
        TranscriberOption("return_audio_data", "false"),
    ))
    private val completed = mutableListOf<FinalSegment>()
    private var stream = -1
    private var origin = 0L
    private var receivedThrough = 0L

    init {
        try {
            engine.loadFromFiles(directory.absolutePath, JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING)
            engine.updateInterval = 0.20
            engine.addListener { event ->
                if (event is TranscriptEvent.LineCompleted) {
                    val line = event.line
                    val start = origin + (line.startTime * SAMPLE_RATE).roundToLong()
                    val end = (origin + ((line.startTime + line.duration) * SAMPLE_RATE).roundToLong())
                        .coerceAtMost(receivedThrough)
                    val text = line.text?.trim().orEmpty()
                    if (text.isNotEmpty() && start >= origin && end > start) {
                        completed += FinalSegment(start, end, text)
                    }
                }
            }
            reset(0)
        } catch (error: Exception) {
            engine.close()
            throw error
        }
    }

    override fun acceptAudio(frame: PcmFrame): List<FinalSegment> {
        receivedThrough = frame.endSample
        val floats = FloatArray(frame.samples.size) { frame.samples[it] / 32768f }
        engine.addAudioToStream(stream, floats, SAMPLE_RATE)
        return drain()
    }

    override fun finish(): List<FinalSegment> {
        engine.stopStream(stream)
        return drain()
    }

    override fun reset(nextSample: Long) {
        if (stream >= 0) engine.freeStream(stream)
        completed.clear()
        origin = nextSample
        receivedThrough = nextSample
        stream = engine.createStream()
        check(stream >= 0) { "Moonshineのストリームを作成できません ($stream)" }
        engine.startStream(stream)
    }

    override fun close() = engine.close()

    private fun drain() = completed.toList().also { completed.clear() }
}

internal class WhisperEngine(
    modelFile: File,
    vadFile: File,
    private val threads: Int,
    silenceMs: Int,
) : SttEngine {
    private val handle = Native.openWhisper(modelFile.absolutePath, vadFile.absolutePath)
        .also { check(it != 0L) { "Whisper/Sileroをロードできません" } }
    private val silenceSamples = SAMPLE_RATE * silenceMs / 1000
    private val preRoll = ArrayDeque<PcmFrame>()
    private val speech = ShortArray(MAX_SEGMENT_SAMPLES)
    private var size = 0
    private var startSample = 0L
    private var firstSpeech = 0L
    private var lastSpeech = 0L
    private var continuation = false

    override fun acceptAudio(frame: PcmFrame): List<FinalSegment> {
        val probability = Native.vad(handle, frame.samples)
        check(probability >= 0f) { "Sileroの推論に失敗しました" }
        val voiced = probability >= 0.50f
        if (size == 0 && !voiced && !continuation) {
            preRoll.addLast(frame)
            while (preRoll.size * FRAME_SAMPLES > SAMPLE_RATE * 300 / 1000) preRoll.removeFirst()
            return emptyList()
        }
        if (size == 0) {
            firstSpeech = frame.startSample
            lastSpeech = firstSpeech
            startSample = preRoll.firstOrNull()?.startSample ?: firstSpeech
            for (prior in preRoll) append(prior.samples, prior.samples.size)
            preRoll.clear()
        }
        val count = minOf(frame.samples.size, speech.size - size)
        append(frame.samples, count)
        if (voiced) lastSpeech = frame.startSample + count
        if (size == speech.size || frame.endSample - lastSpeech >= silenceSamples) {
            val forced = size == speech.size && voiced
            val result = commit()
            continuation = forced
            if (forced && count < frame.samples.size) {
                firstSpeech = frame.startSample + count
                lastSpeech = frame.endSample
                startSample = firstSpeech
                append(frame.samples.copyOfRange(count, frame.samples.size), frame.samples.size - count)
            }
            if (!forced) Native.resetVad(handle)
            return result
        }
        return emptyList()
    }

    override fun finish() = commit()

    override fun reset(nextSample: Long) {
        size = 0
        preRoll.clear()
        continuation = false
        Native.resetVad(handle)
    }

    override fun abort() = Native.abortWhisper(handle)
    override fun close() = Native.closeWhisper(handle)

    private fun append(samples: ShortArray, count: Int) {
        samples.copyInto(speech, size, 0, count)
        size += count
    }

    private fun commit(): List<FinalSegment> {
        val valid = size > 0 && lastSpeech - firstSpeech >= SAMPLE_RATE * 250 / 1000
        size = 0
        if (!valid) return emptyList()
        val pcm = speech.copyOf((lastSpeech - startSample).toInt())
        val text = Native.transcribe(handle, pcm, threads)?.decodeToString(throwOnInvalidSequence = true)?.trim().orEmpty()
        return if (text.isBlank()) emptyList() else listOf(FinalSegment(firstSpeech, lastSpeech, text))
    }
}

internal class PlamoEngine(file: File, threads: Int) : TranslatorEngine {
    private val handle = Native.openPlamo(file.absolutePath, threads)
        .also { check(it != 0L) { "PLaMoをロードできません" } }

    override fun translate(request: TranslationRequest, budgetMs: Long): String? {
        var history = request.history.takeLast(3)
        while (history.isNotEmpty() && Native.tokenCount(handle, history.pfml3().encodeToByteArray()) > 400) {
            history = history.drop(1)
        }
        return Native.translate(handle, pfml3Prompt(request.english, history).encodeToByteArray(), budgetMs)
            ?.decodeToString(throwOnInvalidSequence = true)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun abort() = Native.abortPlamo(handle)
    override fun close() = Native.closePlamo(handle)
}

internal class EngineCache(
    private val models: Models,
    private val asrThreads: Int,
    private val mtThreads: Int,
) : AutoCloseable {
    private var asrEngine: SttEngine? = null
    private var asrKey: Pair<Asr, Int>? = null
    private var mtEngine: TranslatorEngine? = null
    private var mtKey: MtModel? = null

    var lastError: String? = null
        private set

    @Synchronized
    fun preparedFor(options: RunOptions): Boolean =
        asrKey == (options.asr to options.vadSilenceMs) && mtKey == options.mtModel

    @Synchronized
    fun asr(options: RunOptions, trace: Trace?): SttEngine? {
        val key = options.asr to options.vadSilenceMs
        if (key == asrKey) return asrEngine
        closeAsr()
        if (options.asr == Asr.NONE) {
            asrKey = key
            return null
        }
        lastError = null
        val start = nowNs()
        trace?.checkpoint("load_start asr")
        val engine = try {
            check(models.hasAsr(options.asr)) { "ASRモデル未取得" }
            val dir = models.asrDir(options.asr)
            when (options.asr) {
                Asr.MOONSHINE -> MoonshineEngine(dir)
                Asr.WHISPER, Asr.WHISPER_MEDIUM, Asr.WHISPER_TURBO ->
                    WhisperEngine(File(dir, options.asr.whisperFile!!), File(dir, VAD_FILE), asrThreads, options.vadSilenceMs)
                Asr.NONE -> error("unreachable")
            }
        } catch (error: Exception) {
            fail(trace, "asr", error)
            return null
        } catch (error: LinkageError) {
            fail(trace, "asr", error)
            return null
        }
        trace?.event("model_loaded", "role" to "asr", "load_ns" to nowNs() - start)
        trace?.checkpoint("load_return asr loaded=true")
        asrEngine = engine
        asrKey = key
        return engine
    }

    @Synchronized
    fun mt(model: MtModel?, trace: Trace?): TranslatorEngine? {
        if (model == null) {
            closeMt()
            return null
        }
        if (model == mtKey) return mtEngine
        closeMt()
        lastError = null
        val start = nowNs()
        trace?.checkpoint("load_start mt")
        val engine = try {
            check(models.hasMt(model)) { "${model.label}は未取得です" }
            PlamoEngine(models.mtFile(model), mtThreads)
        } catch (error: Exception) {
            fail(trace, "mt", error)
            return null
        } catch (error: LinkageError) {
            fail(trace, "mt", error)
            return null
        }
        trace?.event("model_loaded", "role" to "mt", "load_ns" to nowNs() - start)
        trace?.checkpoint("load_return mt loaded=true")
        mtEngine = engine
        mtKey = model
        return engine
    }

    @Synchronized
    fun clear() {
        closeAsr()
        closeMt()
    }

    override fun close() = clear()

    private fun fail(trace: Trace?, role: String, error: Throwable) {
        lastError = error.message ?: error.javaClass.simpleName
        trace?.checkpoint("load_error $role ${error.javaClass.simpleName}")
        trace?.event("model_error", "role" to role, "reason" to lastError)
    }

    private fun closeAsr() {
        asrEngine?.let { runCatching { it.close() } }
        asrEngine = null
        asrKey = null
    }

    private fun closeMt() {
        mtEngine?.let { runCatching { it.close() } }
        mtEngine = null
        mtKey = null
    }
}

private const val DATASET = "<|plamo:tag|>dataset<|plamo:msg|>translation"
private const val INPUT = "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>"
private const val OUTPUT = "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>"

private fun String.safeText() = replace("<|plamo:", "＜|plamo:")

private fun List<TranslationPair>.pfml3() = joinToString("") {
    INPUT + it.english.safeText() + OUTPUT + it.japanese.safeText()
}

internal fun pfml3Prompt(english: String, history: List<TranslationPair>) =
    DATASET + history.pfml3() + INPUT + english.safeText() + OUTPUT
