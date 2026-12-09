package jp.mimishiori.phaseone

import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal const val ASR_THREADS = 4
internal const val MT_THREADS = 2
private const val NS_PER_MS = 1_000_000L

internal fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
internal fun sampleNs(sample: Long) = sample * (1_000_000_000L / SAMPLE_RATE)

internal data class RunOptions(
    val source: String,
    val pacedWav: Boolean,
    val asr: Asr,
    val mtModel: MtModel?,
    val vadSilenceMs: Int,
    val concurrentInference: Boolean,
) {
    val translate: Boolean get() = mtModel != null
    val stage: ProcessingStage
        get() = when {
            asr == Asr.NONE -> ProcessingStage.RECORD_ONLY
            mtModel == null -> ProcessingStage.ENGLISH_ONLY
            else -> ProcessingStage.TRANSLATE
        }
}

internal data class Caption(val id: Int, val segment: FinalSegment, val finalizedNs: Long)

internal class Trace(directory: File) : AutoCloseable {
    private val writer = File(directory, "events.jsonl").bufferedWriter()
    private val progress = File(directory, "progress.txt")
    private val seen = mutableSetOf<Pair<String, Int>>()
    private var closed = false
    val originNs = nowNs()

    init {
        checkpoint("run_created pid=${Process.myPid()}")
    }

    @Synchronized
    fun checkpoint(stage: String) {
        if (closed) return
        // Persist stage markers before native calls; a process crash cannot flush the trace.
        runCatching { progress.appendText("${(nowNs() - originNs) / NS_PER_MS}ms $stage\n") }
    }

    @Synchronized
    fun event(type: String, vararg fields: Pair<String, Any?>, timeNs: Long = nowNs()) {
        if (closed) return
        val row = JSONObject().put("event", type).put("ns", timeNs - originNs)
        fields.forEach { (k, v) -> row.put(k, v ?: JSONObject.NULL) }
        writer.write(row.toString())
        writer.newLine()
    }

    @Synchronized
    fun drawn(type: String, id: Int, timeNs: Long) {
        if (!closed && seen.add(type to id)) event(type, "id" to id, timeNs = timeNs)
    }

    @Synchronized
    override fun close() {
        closed = true
        writer.close()
    }
}

internal class Benchmark(
    private val context: Context,
    private val models: Models,
) {
    suspend fun run(
        directory: File,
        options: RunOptions,
        source: () -> AudioInput,
        stop: AtomicBoolean,
        trace: Trace,
        engines: EngineCache?,
        status: (String) -> Unit,
        inputClosed: () -> Unit,
        wavSaved: (Long) -> Unit,
        progress: (recordedSamples: Long, transcribedSamples: Long?) -> Unit,
        showEnglish: (Caption) -> Unit,
        showJapanese: (SubtitleRow) -> Unit,
    ) = coroutineScope {
        val manifest = JSONArray()
        for (file in models.manifest(options.asr, options.mtModel)) {
            manifest.put(JSONObject().put("url", file.url).put("name", file.name).put("sha256", file.sha256))
        }
        trace.event(
            "run", "source" to options.source, "paced_wav" to options.pacedWav,
            "asr_requested" to options.asr.name, "mt_requested" to options.translate,
            "processing_stage" to options.stage.name,
            "models_requested" to manifest, "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "os" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT, "os_build" to Build.DISPLAY,
            "package" to context.packageName,
            "app_version" to context.packageManager.getPackageInfo(
                context.packageName, PackageManager.PackageInfoFlags.of(0L),
            ).versionName,
            "sample_rate" to SAMPLE_RATE, "asr_threads" to if (options.asr.isWhisper) ASR_THREADS else null,
            "mt_threads" to MT_THREADS, "silero_silence_ms" to options.vadSilenceMs,
            "mt_model" to options.mtModel?.label, "concurrent_inference" to options.concurrentInference,
            "available_processors" to Runtime.getRuntime().availableProcessors(),
            "asr_input" to "recorded_wav",
            "mt_group_wait_ms" to MT_GROUP_WAIT_MS, "mt_group_max_rows" to MT_GROUP_MAX_ROWS,
            "moonshine_runtime" to "0.1.6", "whisper_runtime" to "1.9.6", "llama_runtime" to "1.1.0",
            "moonshine_onnx_runtime" to "1.24.3",
        )
        val reuse = engines != null
        status(if (engines?.preparedFor(options) == true) "録音を開始" else "モデルを読み込み中")
        val file = File(directory, "audio.wav")
        val recorded = RecordedPcm(file)
        val frames = Channel<PcmFrame>(128)
        val recordingError = AtomicBoolean(false)
        val asrThrough = AtomicLong()
        val asrEnabled = AtomicBoolean(options.asr != Asr.NONE)
        val writer = launch(Dispatchers.IO) {
            writeRecording(file, frames, recorded, stop, recordingError, trace, wavSaved)
        }
        val input = launch(Dispatchers.IO) {
            capture(source, options.pacedWav, stop, frames, recordingError, trace, inputClosed)
        }
        val progressJob = launch {
            while (true) {
                val transcribed = asrThrough.get().takeIf { asrEnabled.get() }
                progress(recorded.writtenSamples, transcribed)
                delay(500)
            }
        }
        val stt = if (engines != null) engines.asr(options, trace) else load(trace, "asr") {
            check(models.hasAsr(options.asr)) { "ASRモデル未取得" }
            val dir = models.asrDir(options.asr)
            when (options.asr) {
                Asr.MOONSHINE -> MoonshineEngine(dir)
                Asr.WHISPER, Asr.WHISPER_MEDIUM, Asr.WHISPER_TURBO ->
                    WhisperEngine(File(dir, options.asr.whisperFile!!), File(dir, VAD_FILE), ASR_THREADS, options.vadSilenceMs)
                Asr.NONE -> null
            }
        }
        asrEnabled.set(stt != null)
        var translator: TranslatorEngine? = null
        try {
            val mtModel = options.mtModel
            translator = if (mtModel != null && stt != null) {
                if (engines != null) engines.mt(mtModel, trace) else load(trace, "mt") {
                    check(models.hasMt(mtModel)) { "${mtModel.label}は未取得です" }
                    PlamoEngine(models.mtFile(mtModel), MT_THREADS)
                }
            } else {
                engines?.mt(null, trace)
                null
            }
            val actualStage = when {
                stt == null -> ProcessingStage.RECORD_ONLY
                translator == null -> ProcessingStage.ENGLISH_ONLY
                else -> ProcessingStage.TRANSLATE
            }
            trace.event("active_engines", "asr" to (if (stt != null) options.asr.name else "NONE"),
                "mt" to (translator != null), "stage" to actualStage.name, "cpu_ms" to Process.getElapsedCpuTime())
            val mode = actualStage.label
            trace.checkpoint("stream_start asr=${if (stt != null) options.asr.name else Asr.NONE.name} mt=${translator != null}")
            stt?.reset(0)
            if (input.isActive) status("計測中・$mode")
            val asrFailed = stream(recorded, writer, recordingError, asrThrough, options, trace, stt, translator,
                status, showEnglish, showJapanese)
            progress(recorded.writtenSamples, asrThrough.get().takeIf { asrEnabled.get() })
            trace.checkpoint("closing_engines")
            status(if (asrFailed) "計測終了・文字起こしに未処理あり" else "計測終了・$mode")
        } finally {
            progressJob.cancel()
            if (!reuse) {
                translator?.close()
                stt?.close()
            }
        }
        trace.checkpoint(if (reuse) "engines_kept" else "engines_closed")
    }

    private suspend fun <T> load(trace: Trace, name: String, init: () -> T?): T? =
        withContext(Dispatchers.IO) {
            val start = nowNs()
            try {
                trace.checkpoint("load_start $name")
                init().also { if (it != null) trace.event("model_loaded", "role" to name, "load_ns" to nowNs() - start) }
                    .also { trace.checkpoint("load_return $name loaded=${it != null}") }
            } catch (error: Exception) {
                trace.checkpoint("load_error $name ${error.javaClass.simpleName}")
                trace.event("model_error", "role" to name, "reason" to message(error))
                null
            } catch (error: LinkageError) {
                trace.checkpoint("load_error $name ${error.javaClass.simpleName}")
                trace.event("model_error", "role" to name, "reason" to message(error))
                null
            }
        }

    private suspend fun stream(
        recorded: RecordedPcm,
        writer: Job,
        recordingError: AtomicBoolean,
        asrThrough: AtomicLong,
        options: RunOptions,
        trace: Trace,
        stt: SttEngine?,
        translator: TranslatorEngine?,
        status: (String) -> Unit,
        showEnglish: (Caption) -> Unit,
        showJapanese: (SubtitleRow) -> Unit,
    ) = coroutineScope {
        val actualStage = when {
            stt == null -> ProcessingStage.RECORD_ONLY
            translator == null -> ProcessingStage.ENGLISH_ONLY
            else -> ProcessingStage.TRANSLATE
        }
        val asrFailedAt = AtomicLong(-1)
        val inference = if (options.concurrentInference) null else Mutex()
        fun untranslated(id: Int, reason: String, sourceIds: JSONArray = JSONArray(listOf(id))) =
            trace.event("mt_missing", "id" to id, "source_ids" to sourceIds, "reason" to reason)
        val translate = Channel<Caption>(Channel.UNLIMITED)

        val mt = launch(Dispatchers.Default) {
            if (translator == null) return@launch
            val history = ArrayDeque<TranslationPair>()
            val groups = TranslationGroups(translate)
            while (true) {
                val group = groups.next() ?: break
                inference.runInference {
                    val start = nowNs()
                    val id = group.first().id
                    val sourceIds = JSONArray(group.map { it.id })
                    val english = group.joinToString(" ") { it.segment.english }
                    val pendingNs = start - group.first().finalizedNs
                    trace.event("mt_start", "id" to id, "source_ids" to sourceIds, "queue_ns" to pendingNs, timeNs = start)
                    try {
                        trace.checkpoint("mt_enter id=$id")
                        val useHistory = start - group.last().finalizedNs < (MT_GROUP_WAIT_MS + 800) * NS_PER_MS
                        val text = translator.translate(
                            TranslationRequest(english, if (useHistory) history.toList() else emptyList()),
                        )
                        trace.checkpoint("mt_return id=$id completed=${text != null}")
                        val end = nowNs()
                        if (text == null) {
                            untranslated(id, "mt_failed_or_limit", sourceIds)
                            return@runInference
                        }
                        val subtitle = SubtitleRow(id, group.minOf { it.segment.startSample },
                            group.maxOf { it.segment.endSample }, text)
                        trace.event("mt_final", "id" to id, "source_ids" to sourceIds, "ja" to text,
                            "start" to subtitle.startSample, "end" to subtitle.endSample,
                            "inference_ns" to end - start, timeNs = end)
                        showJapanese(subtitle)
                        history.addLast(TranslationPair(english, text))
                        if (history.size > 3) history.removeFirst()
                    } catch (error: Exception) {
                        untranslated(id, message(error), sourceIds)
                    }
                }
            }
        }
        val asr = launch(Dispatchers.Default) {
            var confirmedThrough = 0L
            var nextCheckpointSample = 0L
            var id = 0
            fun emit(segments: List<FinalSegment>, inferenceNs: Long) {
                val time = nowNs()
                for (segment in segments) {
                    if (segment.endSample - segment.startSample > MAX_SEGMENT_SAMPLES) {
                        trace.event("boundary_violation", "start" to segment.startSample, "end" to segment.endSample)
                    }
                    val item = Caption(++id, segment, time)
                    trace.event(
                        "asr_final", "id" to item.id, "start" to segment.startSample,
                        "end" to segment.endSample, "en" to segment.english, "last_call_ns" to inferenceNs,
                        timeNs = time,
                    )
                    confirmedThrough = maxOf(confirmedThrough, segment.endSample)
                    showEnglish(item)
                    if (translator != null) translate.trySend(item)
                    else if (options.translate) untranslated(item.id, "mt_unavailable")
                }
            }
            try {
                if (stt == null) return@launch
                recorded.forEachFrame { frame ->
                    val logFrame = frame.startSample >= nextCheckpointSample
                    inference.runInference {
                        val start = nowNs()
                        if (logFrame) {
                            trace.checkpoint("asr_enter sample=${frame.startSample}")
                            nextCheckpointSample = frame.startSample + SAMPLE_RATE
                        }
                        val segments = stt.acceptAudio(frame)
                        asrThrough.set(frame.endSample)
                        emit(segments, nowNs() - start)
                    }
                }
                inference.runInference {
                    val start = nowNs()
                    trace.checkpoint("asr_finish_enter")
                    emit(stt.finish(), nowNs() - start)
                    trace.checkpoint("asr_finish_return")
                }
                trace.event("asr_drained", "processed_samples" to asrThrough.get())
            } catch (error: Exception) {
                trace.checkpoint("asr_error ${error.javaClass.simpleName}")
                asrFailedAt.set(confirmedThrough)
                trace.event("asr_error", "start" to confirmedThrough, "reason" to message(error))
                status("文字起こしを続行できません・元音声は保存します")
            } finally {
                translate.close()
            }
        }
        val health = launch(Dispatchers.IO) {
            val power = context.getSystemService(PowerManager::class.java)
            val battery = context.getSystemService(BatteryManager::class.java)
            var peakPss = 0
            while (true) {
                val pss = Debug.getPss().toInt()
                peakPss = maxOf(peakPss, pss)
                trace.event(
                    "health", "sample" to recorded.writtenSamples, "pss_kib" to pss, "peak_sampled_pss_kib" to peakPss,
                    "native_heap_bytes" to Debug.getNativeHeapAllocatedSize(),
                    "cpu_ms" to Process.getElapsedCpuTime(),
                    "thermal_status" to power.currentThermalStatus,
                    "battery_pct" to battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                    "charge_uah" to battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
                    "charging" to battery.isCharging,
                )
                delay(5_000)
            }
        }

        writer.join()
        if (stt != null && !asr.isCompleted) status("残りの音声を文字起こし中")
        asr.join()
        if (translator != null && !mt.isCompleted) {
            status("残りの英文を翻訳中")
            trace.event("mt_drain_start")
        }
        mt.join()
        health.cancel()
        // Let the last submitted captions reach a frame before closing the trace.
        delay(150)
        val failed = asrFailedAt.get()
        val written = recorded.writtenSamples
        if (failed >= 0 && written > failed) {
            trace.event("asr_gap", "start" to failed, "end" to written, "reason" to "asr_error")
        }
        trace.event("end", "written_samples" to written, "recording_error" to recordingError.get(),
            "stage" to actualStage.name, "cpu_ms" to Process.getElapsedCpuTime())
        check(!recordingError.get()) { "入力または録音エラー。保存できた範囲は結果ZIPにあります" }
        failed >= 0
    }

    private suspend fun capture(
        source: () -> AudioInput,
        paced: Boolean,
        stop: AtomicBoolean,
        frames: Channel<PcmFrame>,
        recordingError: AtomicBoolean,
        trace: Trace,
        inputClosed: () -> Unit,
    ) {
        try {
            source().use { input ->
                input.start()
                trace.checkpoint("input_open")
                val origin = nowNs()
                trace.event("input_start", timeNs = origin)
                var position = 0L
                while (!stop.get()) {
                    val samples = input.read() ?: break
                    val endSample = position + samples.size
                    if (paced) {
                        val aheadNs = origin + sampleNs(endSample) - nowNs()
                        if (aheadNs > 0) delay((aheadNs + NS_PER_MS - 1) / NS_PER_MS)
                    }
                    if (stop.get()) break
                    val frame = PcmFrame(position, samples, nowNs())
                    check(frames.trySend(frame).isSuccess) { "録音書き込みが追いつきません" }
                    position = endSample
                }
                trace.event("input_end", "sample" to position, "manual_stop" to stop.get())
            }
        } catch (error: Exception) {
            recordingError.set(true)
            trace.checkpoint("input_error ${error.javaClass.simpleName}")
            trace.event("input_error", "reason" to message(error))
        } finally {
            inputClosed()
            frames.close()
        }
    }

    private suspend fun writeRecording(
        file: File,
        frames: Channel<PcmFrame>,
        recorded: RecordedPcm,
        stop: AtomicBoolean,
        recordingError: AtomicBoolean,
        trace: Trace,
        wavSaved: (Long) -> Unit,
    ) {
        try {
            WavWriter(file).use { wav ->
                var nextClockSample = 0L
                for (frame in frames) {
                    wav.write(frame)
                    recorded.published(wav.writtenSamples)
                    if (frame.endSample >= nextClockSample) {
                        trace.event("input_clock", "sample" to frame.endSample, timeNs = frame.capturedNs)
                        nextClockSample += SAMPLE_RATE
                    }
                }
            }
        } catch (error: Exception) {
            recordingError.set(true)
            trace.event("recording_error", "sample" to recorded.writtenSamples, "reason" to message(error))
            stop.set(true)
        } finally {
            val written = recorded.writtenSamples
            val failed = recordingError.get()
            trace.event("wav_finalized", "written_samples" to written, "recording_error" to failed)
            if (!failed && written > 0L) wavSaved(written)
            recorded.finish()
        }
    }
}

private fun message(error: Throwable) = error.message ?: error.javaClass.simpleName

private suspend fun <T> Mutex?.runInference(action: () -> T): T =
    if (this == null) action() else withLock(action = action)
