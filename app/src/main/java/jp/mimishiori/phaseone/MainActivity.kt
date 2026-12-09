package jp.mimishiori.phaseone

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.ArrayList
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : ComponentActivity() {
    private val model by viewModels<BenchViewModel>()

    override fun onStop() {
        model.stopPlayback()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MimishioriTheme {
                val state by model.state.collectAsState()
                val page = model.page
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = page != PocPage.HOME && !settingsOpen) { model.back() }
                val pickWav = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) model.pickWav(uri)
                }
                val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
                    if (it != null) model.export(it)
                }
                val exportCrash = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
                    if (it != null) model.exportCrash(it)
                }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    if (it) model.recordMic() else model.notice("マイクを使うには権限を許可してください")
                }
                val recordMic = {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        model.recordMic()
                    } else permission.launch(Manifest.permission.RECORD_AUDIO)
                }
                val openSettings = { settingsOpen = true }
                when (page) {
                    PocPage.HOME -> RecordingHome(
                        state, newTranslation = model::openPreparation, openRecording = model::openRecording,
                        renameRecording = model::renameRecording, deleteRecording = model::deleteRecording,
                        shareRecording = model::shareRecording,
                        openSettings = openSettings,
                    )
                    PocPage.PREPARE -> RecordingPreparation(
                        state, record = recordMic, back = model::back, openSettings = openSettings,
                        selectStage = model::selectRecordingStage,
                        download = model::download, downloadMt = model::downloadMt,
                        preload = model::preloadModels, release = model::releaseModels,
                        sampleResources = model::sampleResources,
                    )
                    PocPage.SESSION -> PocScreen(
                        state = state,
                        stop = model::stop,
                        playFrom = model::playFrom,
                        play = model::playPlayback,
                        seek = model::seekPlayback,
                        stopPlayback = model::stopPlayback,
                        drawn = model::drawn,
                        back = model::back,
                        openSettings = openSettings,
                        renameRecording = model::renameRecording,
                        sampleResources = model::sampleResources,
                    )
                    PocPage.COMPARISON -> BenchScreen(
                        state = state,
                        selectAsr = model::selectAsr,
                        toggleMt = model::toggleMt,
                        selectMtModel = model::selectMtModel,
                        toggleConcurrent = model::toggleConcurrent,
                        selectSilence = model::selectSilence,
                        download = model::download,
                        downloadMt = model::downloadMt,
                        pickWav = { pickWav.launch(arrayOf("audio/*", "application/octet-stream")) },
                        runWav = model::runWav,
                        runSample = model::runSample,
                        runMic = recordMic,
                        stop = model::stop,
                        goldTranslation = model::goldTranslation,
                        export = { export.launch("mimishiori-${state.lastRun}.zip") },
                        exportCrash = { exportCrash.launch("mimishiori-crash.zip") },
                        drawn = model::drawn,
                        leaveComparison = model::back,
                        notices = { assets.open("THIRD_PARTY.txt").bufferedReader().use { it.readText() } },
                    )
                }
                if (settingsOpen && page != PocPage.COMPARISON) {
                    RecordingTranslationSettings(
                        state, model::selectRecordingAsr, model::selectRecordingMtModel, model::toggleRecordingConcurrent,
                        model::toggleLoadDisplay,
                        close = { settingsOpen = false },
                        openComparison = {
                            settingsOpen = false
                            model.openComparison()
                        },
                    )
                }
            }
        }
    }
}

internal enum class PocPage { HOME, PREPARE, SESSION, COMPARISON }

private const val DEFAULT_VAD_SILENCE_MS = 600
private const val PROCESSING_STAGE_KEY = "processing_stage"

internal enum class PreloadState { IDLE, LOADING, READY, FAILED }

internal data class PreloadStatus(
    val state: PreloadState = PreloadState.IDLE,
    val elapsedMs: Long = 0,
    val durationMs: Long? = null,
    val error: String? = null,
)

internal data class BenchState(
    val asr: Asr = Asr.MOONSHINE,
    val translate: Boolean = true,
    val silenceMs: Int = DEFAULT_VAD_SILENCE_MS,
    val available: Set<Asr> = emptySet(),
    val availableMt: Set<MtModel> = emptySet(),
    val mtModel: MtModel = MtModel.TWO_B,
    val concurrentInference: Boolean = false,
    val recordingAsr: Asr = Asr.MOONSHINE,
    val recordingMtModel: MtModel = MtModel.POC_DEFAULT,
    val recordingStagePreference: ProcessingStage? = null,
    val recordingConcurrent: Boolean = false,
    val wavName: String? = null,
    val running: Boolean = false,
    val canStop: Boolean = false,
    val busy: Boolean = false,
    val status: String = "英語の講演を録音し、日本語字幕で追えます",
    val english: Caption? = null,
    val japanese: SubtitleRow? = null,
    val lastRun: String? = null,
    val liveSubtitles: List<SubtitleRow> = emptyList(),
    val liveTranslations: List<SubtitleRow> = emptyList(),
    val liveStage: ProcessingStage? = null,
    val recordedSamples: Long = 0,
    val transcribedSamples: Long? = null,
    val recordingSaved: Boolean = false,
    val recordingsLoading: Boolean = true,
    val recordings: List<RecordingEntry> = emptyList(),
    val historyError: String? = null,
    val recordingDraft: RecordingDraft? = null,
    val openedRecording: SavedRecording? = null,
    val playbackPositionMs: Long = 0,
    val playbackActive: Boolean = false,
    val loadDisplay: Boolean = true,
    val resource: ResourceUsage? = null,
    val preload: PreloadStatus = PreloadStatus(),
) {
    val recordingStage: ProcessingStage
        get() = ProcessingStage.effective(
            recordingStagePreference, recordingAsr, available, recordingMtModel, availableMt,
        )

    val recordingStageFallback: Boolean
        get() = recordingStagePreference != null && recordingStage != recordingStagePreference

    fun runOptions(label: String, paced: Boolean, comparison: Boolean): RunOptions {
        val stage = if (comparison) {
            when {
                asr == Asr.NONE -> ProcessingStage.RECORD_ONLY
                !translate -> ProcessingStage.ENGLISH_ONLY
                else -> ProcessingStage.TRANSLATE
            }
        } else {
            recordingStage
        }
        val runAsr = when {
            comparison -> asr
            stage == ProcessingStage.RECORD_ONLY -> Asr.NONE
            else -> recordingAsr.takeIf { it in available } ?: Asr.NONE
        }
        val runMt = when {
            comparison -> mtModel.takeIf { translate }
            stage == ProcessingStage.TRANSLATE -> recordingMtModel.takeIf { it in availableMt }
            else -> null
        }
        val concurrent = if (comparison) concurrentInference else recordingConcurrent
        return RunOptions(label, paced, runAsr, runMt, if (comparison) silenceMs else DEFAULT_VAD_SILENCE_MS,
            runMt != null && concurrent)
    }
}

internal class BenchViewModel(private val app: Application) : AndroidViewModel(app) {
    var page by mutableStateOf(PocPage.HOME)
        private set
    private var comparisonFrom = PocPage.HOME
    private val models = Models(File(app.filesDir, "models"))
    private val reports = File(app.filesDir, "phase1")
    private val recordingPreferences = app.getSharedPreferences("recording", Context.MODE_PRIVATE)
    private val recordingMetadata = Mutex()
    private var wav: Uri? = null
    private var player: MediaPlayer? = null
    private var playbackProgress: Job? = null
    private var stop = AtomicBoolean()
    @Volatile private var trace: Trace? = null
    private val engines = EngineCache(models, ASR_THREADS, MT_THREADS)
    private var preloadTimer: Job? = null
    private var resourceJob: Job? = null
    private var lastCpuSample: CpuSample? = null
    private val mutable = MutableStateFlow(BenchState(
        available = Asr.entries.filter { models.hasAsr(it) }.toSet(),
        availableMt = MtModel.entries.filter(models::hasMt).toSet(),
        recordingAsr = Asr.entries.firstOrNull {
            it != Asr.NONE && it.name == recordingPreferences.getString("asr_model", null)
        } ?: Asr.MOONSHINE,
        recordingMtModel = recordingPreferences.getString("mt_model", null)
            ?.let { name -> MtModel.entries.firstOrNull { it.name == name } } ?: MtModel.POC_DEFAULT,
        recordingStagePreference = recordingPreferences.getString(PROCESSING_STAGE_KEY, null)
            ?.let { name -> ProcessingStage.entries.firstOrNull { it.name == name } },
        recordingConcurrent = recordingPreferences.getBoolean("concurrent_inference", false),
        loadDisplay = recordingPreferences.getBoolean("load_display", true),
        lastRun = latestReportId(),
    ))
    val state = mutable.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val entries = reports.listFiles().orEmpty().mapNotNull { readRecording(it)?.entry }
            mutable.update {
                it.copy(recordingsLoading = false,
                    recordings = (it.recordings + entries).distinctBy(RecordingEntry::id).sortedByDescending(RecordingEntry::id))
            }
        }
    }

    fun openPreparation() {
        if (mutable.value.busy) return
        notice("録音を始めると、取得済みのモデルで字幕を作ります")
        page = PocPage.PREPARE
    }

    fun openRecording(entry: RecordingEntry) {
        if (mutable.value.busy) return
        stopPlayback()
        mutable.update { it.copy(openedRecording = null, historyError = null, playbackPositionMs = 0, status = "録音を読み込み中") }
        page = PocPage.SESSION
        task {
            recordingMetadata.withLock {
                val recording = readRecording(File(reports, entry.id)) ?: error("録音を開けませんでした")
                mutable.update { it.copy(openedRecording = recording, status = "保存済みの録音") }
            }
        }
    }

    fun renameRecording(id: String, name: String) {
        viewModelScope.launch {
            recordingMetadata.withLock {
                val current = mutable.value
                if (current.recordingDraft?.id != id && current.recordings.none { it.id == id }) return@withLock
                val title = name.trim()
                val written = withContext(Dispatchers.IO) {
                    runCatching { writeRecordingTitle(File(reports, id), title) }
                }
                if (written.isFailure) {
                    historyError("名前を変更できませんでした")
                    return@withLock
                }
                mutable.update { state ->
                    state.copy(
                        historyError = null,
                        recordingDraft = state.recordingDraft?.let { if (it.id == id) it.copy(title = title) else it },
                        recordings = state.recordings.map { if (it.id == id) it.copy(title = title) else it },
                        openedRecording = state.openedRecording?.let {
                            if (it.entry.id == id) it.copy(entry = it.entry.copy(title = title)) else it
                        },
                    )
                }
            }
        }
    }

    fun deleteRecording(entry: RecordingEntry) = task(onError = { historyError("録音を削除できませんでした") }) {
        recordingMetadata.withLock {
            historyError(null)
            check(File(reports, entry.id).deleteRecursively())
            val lastRun = if (mutable.value.lastRun == entry.id) latestReportId() else mutable.value.lastRun
            mutable.update {
                val wasOpened = it.openedRecording?.entry?.id == entry.id
                it.copy(recordings = it.recordings.filterNot { recording -> recording.id == entry.id }, lastRun = lastRun,
                    openedRecording = if (wasOpened) null else it.openedRecording,
                    playbackPositionMs = if (wasOpened) 0 else it.playbackPositionMs)
            }
        }
    }

    fun shareRecording(entry: RecordingEntry, items: Collection<ShareItem>) =
        task(onError = { historyError("共有できませんでした") }) {
            val selected = items.distinct()
            if (selected.isEmpty()) return@task
            historyError(null)
            val recording = recordingMetadata.withLock {
                withContext(Dispatchers.IO) { readRecording(File(reports, entry.id)) }
            } ?: error("録音を読み込めませんでした")
            val files = withContext(Dispatchers.IO) { writeShareFiles(app.cacheDir, recording, selected) }
            val uris = files.map { file ->
                FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            }
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = selected.single().mimeType
                    putExtra(Intent.EXTRA_STREAM, uris.single())
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                }
            }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            withContext(Dispatchers.Main) {
                app.startActivity(
                    Intent.createChooser(send, "共有")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
            }
        }

    private fun historyError(message: String?) = mutable.update { it.copy(historyError = message) }

    private fun latestReportId() =
        reports.listFiles()?.filter { File(it, "events.jsonl").isFile }?.maxByOrNull { it.name }?.name

    fun openComparison() {
        if (mutable.value.busy) return
        stopPlayback()
        comparisonFrom = page
        page = PocPage.COMPARISON
    }

    fun back() {
        if (mutable.value.busy) return
        stopPlayback()
        page = if (page == PocPage.COMPARISON) comparisonFrom else PocPage.HOME
    }

    fun selectAsr(asr: Asr) = mutable.update { it.copy(asr = asr) }
    fun toggleMt(value: Boolean) = mutable.update { it.copy(translate = value) }
    fun selectMtModel(value: MtModel) = mutable.update { it.copy(mtModel = value) }
    fun toggleConcurrent(value: Boolean) = mutable.update { it.copy(concurrentInference = value) }
    fun selectRecordingAsr(value: Asr) {
        if (mutable.value.busy || mutable.value.recordingAsr == value) return
        recordingPreferences.edit().putString("asr_model", value.name).apply()
        mutable.update { it.copy(recordingAsr = value) }
        reloadIfLoaded()
    }

    fun selectRecordingMtModel(value: MtModel) {
        if (mutable.value.busy || mutable.value.recordingMtModel == value) return
        recordingPreferences.edit().putString("mt_model", value.name).apply()
        mutable.update { it.copy(recordingMtModel = value) }
        reloadIfLoaded()
    }

    fun selectRecordingStage(value: ProcessingStage) {
        val current = mutable.value
        if (current.busy || current.recordingStagePreference == value) return
        if (!value.isAvailable(current.recordingAsr, current.available, current.recordingMtModel, current.availableMt)) return
        recordingPreferences.edit().putString(PROCESSING_STAGE_KEY, value.name).apply()
        mutable.update { it.copy(recordingStagePreference = value) }
        reloadIfLoaded()
    }

    fun toggleRecordingConcurrent(value: Boolean) {
        recordingPreferences.edit().putBoolean("concurrent_inference", value).apply()
        mutable.update { it.copy(recordingConcurrent = value) }
    }

    fun preloadModels() {
        val selected = mutable.value
        if (selected.busy || selected.preload.state == PreloadState.LOADING) return
        val options = selected.runOptions("preload", paced = false, comparison = false)
        if (options.asr == Asr.NONE) {
            notice("録音のみではモデルを読み込みません")
            return
        }
        val started = SystemClock.elapsedRealtime()
        mutable.update { it.copy(preload = PreloadStatus(state = PreloadState.LOADING)) }
        preloadTimer?.cancel()
        preloadTimer = viewModelScope.launch {
            while (true) {
                val elapsed = SystemClock.elapsedRealtime() - started
                mutable.update { it.copy(preload = it.preload.copy(elapsedMs = elapsed)) }
                delay(200)
            }
        }
        task {
            try {
                val asr = engines.asr(options, null)
                val asrFailed = asr == null
                val translator = if (asrFailed) {
                    engines.mt(null, null)
                    null
                } else {
                    engines.mt(options.mtModel, null)
                }
                val mtFailed = options.mtModel != null && translator == null
                val ready = !asrFailed && !mtFailed
                val duration = SystemClock.elapsedRealtime() - started
                mutable.update {
                    it.copy(preload = PreloadStatus(
                        state = if (ready) PreloadState.READY else PreloadState.FAILED,
                        durationMs = duration,
                        error = if (ready) null else engines.lastError ?: "モデルを読み込めませんでした",
                    ))
                }
            } finally {
                preloadTimer?.cancel()
                preloadTimer = null
                sampleResources()
            }
        }
    }

    fun releaseModels() = task {
        engines.clear()
        mutable.update { it.copy(preload = PreloadStatus()) }
        notice("モデルをメモリから解放しました")
        sampleResources()
    }

    private fun reloadIfLoaded() {
        if (mutable.value.preload.state != PreloadState.READY) return
        val options = mutable.value.runOptions("preload", paced = false, comparison = false)
        if (options.asr == Asr.NONE) {
            task {
                engines.clear()
                mutable.update { it.copy(preload = PreloadStatus()) }
                sampleResources()
            }
        } else {
            preloadModels()
        }
    }

    fun toggleLoadDisplay(value: Boolean) {
        recordingPreferences.edit().putBoolean("load_display", value).apply()
        mutable.update { it.copy(loadDisplay = value, resource = if (value) it.resource else null) }
        if (!value) {
            lastCpuSample = null
            resourceJob?.cancel()
            resourceJob = null
        }
    }

    fun sampleResources() {
        if (!mutable.value.loadDisplay || resourceJob?.isActive == true) return
        resourceJob = viewModelScope.launch(Dispatchers.IO) {
            val sample = CpuSample(Process.getElapsedCpuTime(), SystemClock.elapsedRealtime())
            val previous = lastCpuSample?.takeIf { sample.wallMs - it.wallMs in 500..10_000 }
            lastCpuSample = sample
            val usage = readResourceUsage(app, previous, sample)
            mutable.update { if (it.loadDisplay) it.copy(resource = usage) else it }
        }
    }

    fun selectSilence(ms: Int) = mutable.update { it.copy(silenceMs = ms) }
    fun notice(status: String) = mutable.update { it.copy(status = status) }

    fun pickWav(uri: Uri) {
        wav = uri
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "選択したWAV"
        mutable.update { it.copy(wavName = name) }
    }

    fun download(asr: Asr) = task {
        models.download(asr, ::notice)
        refreshModels()
    }

    fun downloadMt(model: MtModel) = task {
        models.downloadMt(model, ::notice)
        refreshModels()
    }

    private fun refreshModels() {
        mutable.update {
            it.copy(
                available = Asr.entries.filter { installed -> models.hasAsr(installed) }.toSet(),
                availableMt = MtModel.entries.filter(models::hasMt).toSet(),
                status = "モデル取得・検証完了",
            )
        }
        val options = mutable.value.runOptions("preload", paced = false, comparison = false)
        val stillReady = mutable.value.preload.state == PreloadState.READY &&
            options.asr != Asr.NONE && engines.preparedFor(options)
        if (mutable.value.preload.state == PreloadState.READY && !stillReady) {
            engines.clear()
            mutable.update { it.copy(preload = PreloadStatus()) }
        }
    }

    fun runSample() = start("jfk.wav", paced = true) { WavInput(app.assets.open("jfk.wav")) }

    fun runWav() {
        val uri = wav ?: return
        start(mutable.value.wavName ?: "WAV", paced = true) {
            WavInput(checkNotNull(app.contentResolver.openInputStream(uri)) { "WAVを開けません" })
        }
    }

    fun recordMic() {
        val comparison = page == PocPage.COMPARISON
        if (mutable.value.busy || (!comparison && page != PocPage.PREPARE)) return
        if (!comparison) page = PocPage.SESSION
        start("microphone", paced = false, comparison = comparison, source = ::MicInput)
    }

    fun playFrom(sample: Long) = startPlayback(playbackMs(sample))

    fun playPlayback() = startPlayback(mutable.value.playbackPositionMs)

    fun seekPlayback(positionMs: Long) {
        val state = mutable.value
        val durationMs = state.openedRecording?.durationMs ?: return
        if (state.busy) return
        val targetMs = positionMs.coerceIn(0, durationMs)
        if (state.playbackActive && targetMs < durationMs) startPlayback(targetMs)
        else stopPlaybackAt(targetMs)
    }

    private fun startPlayback(positionMs: Long) {
        val state = mutable.value
        val recording = state.openedRecording ?: return
        if (state.busy) return
        val startMs = if (positionMs in 0 until recording.durationMs) positionMs else 0L
        releasePlayback()
        try {
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            FileInputStream(recording.audio).use { media.setDataSource(it.fd) }
            fun beginPlayback(prepared: MediaPlayer) {
                if (prepared != player) return
                prepared.start()
                playbackProgress = viewModelScope.launch {
                    while (true) {
                        val position = prepared.currentPosition.toLong().coerceIn(0, recording.durationMs)
                        mutable.update { it.copy(playbackPositionMs = position) }
                        delay(200)
                    }
                }
            }
            media.setOnPreparedListener {
                if (it != player) return@setOnPreparedListener
                if (startMs == 0L) beginPlayback(it)
                else it.seekTo(startMs, MediaPlayer.SEEK_CLOSEST)
            }
            media.setOnSeekCompleteListener(::beginPlayback)
            media.setOnCompletionListener { if (it == player) stopPlaybackAt(recording.durationMs) }
            media.setOnErrorListener { failed, _, _ ->
                if (failed == player) {
                    stopPlaybackAt(mutable.value.playbackPositionMs)
                    notice("元音声を再生できませんでした")
                }
                true
            }
            mutable.update { it.copy(playbackPositionMs = startMs, playbackActive = true) }
            media.prepareAsync()
        } catch (_: Exception) {
            stopPlaybackAt(startMs)
            notice("元音声を再生できませんでした")
        }
    }

    fun stopPlayback() {
        val positionMs = if (playbackProgress != null) runCatching { player?.currentPosition?.toLong() }.getOrNull()
            else null
        stopPlaybackAt(positionMs ?: mutable.value.playbackPositionMs)
    }

    private fun stopPlaybackAt(positionMs: Long) {
        releasePlayback()
        mutable.update {
            it.copy(playbackActive = false, playbackPositionMs = positionMs.coerceIn(0, it.openedRecording?.durationMs ?: 0))
        }
    }

    private fun releasePlayback() {
        playbackProgress?.cancel()
        playbackProgress = null
        player?.release()
        player = null
    }

    override fun onCleared() {
        stopPlayback()
        preloadTimer?.cancel()
        resourceJob?.cancel()
        // 推論中にネイティブのハンドルを閉じると落ちるため、実行中はプロセス終了に任せる。
        if (!mutable.value.busy) engines.close()
        super.onCleared()
    }

    fun stop() {
        stop.set(true)
        mutable.update { it.copy(canStop = false, status = "入力を停止中・WAVを確定しています") }
    }

    fun drawn(type: String, id: Int) {
        runCatching { trace?.drawn(type, id, nowNs()) }
    }

    private fun start(label: String, paced: Boolean, comparison: Boolean = true, source: () -> AudioInput) {
        val selected = mutable.value
        if (selected.busy) return
        stopPlayback()
        val options = selected.runOptions(label, paced, comparison)
        mutable.update {
            it.copy(liveStage = options.stage,
                historyError = null,
                openedRecording = if (comparison) it.openedRecording else null,
                playbackPositionMs = if (comparison) it.playbackPositionMs else 0)
        }
        task(running = true, canStop = true) {
            val dir = newRun()
            if (!comparison) mutable.update { it.copy(recordingDraft = RecordingDraft(dir.name)) }
            try {
                Trace(dir).use { activeTrace ->
                    trace = activeTrace
                    Benchmark(app, models).run(
                        dir, options, source, stop, activeTrace, if (comparison) null else engines, ::notice,
                        { mutable.update { it.copy(canStop = false, status = "入力終了・WAVを確定中") } },
                        { samples -> mutable.update { it.copy(recordedSamples = samples, recordingSaved = true) } },
                        { recorded, transcribed ->
                            mutable.update { it.copy(recordedSamples = maxOf(it.recordedSamples, recorded), transcribedSamples = transcribed) }
                        },
                        { en -> mutable.update {
                            it.copy(english = en, liveSubtitles = it.liveSubtitles +
                                SubtitleRow(en.id, en.segment.startSample, en.segment.endSample, en.segment.english))
                        } },
                        { ja -> mutable.update { it.copy(japanese = ja, liveTranslations = it.liveTranslations + ja) } },
                    )
                }
            } finally {
                trace = null
                recordingMetadata.withLock {
                    val saved = readRecording(dir)
                    mutable.update {
                        it.copy(lastRun = dir.name, recordingDraft = null,
                            openedRecording = if (comparison) it.openedRecording else saved,
                            recordings = if (saved == null) it.recordings
                            else (listOf(saved.entry) + it.recordings).distinctBy(RecordingEntry::id).sortedByDescending(RecordingEntry::id))
                    }
                }
                if (!comparison) {
                    val ready = options.asr != Asr.NONE && engines.preparedFor(options)
                    mutable.update {
                        it.copy(preload = when {
                            ready -> PreloadStatus(PreloadState.READY, durationMs = it.preload.durationMs)
                            it.preload.state == PreloadState.READY -> PreloadStatus()
                            else -> it.preload
                        })
                    }
                }
            }
        }
    }

    fun goldTranslation(english: String) = task(running = true) {
        val mtModel = mutable.value.mtModel
        require(english.isNotBlank() && models.hasMt(mtModel))
        val dir = newRun()
        try {
            Trace(dir).use { log ->
                log.event("gold_translation", "en" to english, "os" to android.os.Build.VERSION.RELEASE,
                    "device" to android.os.Build.MODEL, "mt_threads" to MT_THREADS,
                    "model_sha256" to mtModel.file.sha256)
                notice("正解英文を翻訳中")
                log.checkpoint("load_start mt")
                PlamoEngine(models.mtFile(mtModel), MT_THREADS).use { translator ->
                    log.checkpoint("mt_enter gold")
                    val start = nowNs()
                    val text = translator.translate(TranslationRequest(english, emptyList()), 15_000)
                    log.checkpoint("mt_return gold completed=${text != null}")
                    if (text == null) {
                        log.event("mt_missing", "reason" to "mt_failed_or_limit")
                        error("翻訳が完了しませんでした")
                    }
                    log.event("mt_final", "ja" to text, "inference_ns" to nowNs() - start)
                    mutable.update { it.copy(japanese = SubtitleRow(0, 0, 0, text), status = "正解英文の翻訳完了") }
                }
            }
        } finally {
            mutable.update { it.copy(lastRun = dir.name) }
        }
    }

    fun export(uri: Uri) {
        val id = mutable.value.lastRun ?: return
        task {
            val output = checkNotNull(app.contentResolver.openOutputStream(uri, "wt"))
            ZipOutputStream(output.buffered()).use { zip ->
                File(reports, id).listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.name))
                    file.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            notice("結果ZIPを保存しました")
        }
    }

    fun exportCrash(uri: Uri) = task {
        val output = checkNotNull(app.contentResolver.openOutputStream(uri, "wt"))
        ZipOutputStream(output.buffered()).use { writeCrashReport(app, reports, it) }
        notice("終了診断ZIPを保存しました")
    }

    private fun newRun() = File(reports, "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}")
        .also { check(it.mkdirs()) { "結果を作成できません" } }

    private fun task(
        running: Boolean = false,
        canStop: Boolean = false,
        onError: (String) -> Unit = ::notice,
        action: suspend () -> Unit,
    ) {
        if (mutable.value.busy) return
        stop = AtomicBoolean()
        mutable.update {
            if (running) it.copy(busy = true, running = true, canStop = canStop,
                english = null, japanese = null, liveSubtitles = emptyList(), liveTranslations = emptyList(),
                recordedSamples = 0, transcribedSamples = null, recordingSaved = false)
            else it.copy(busy = true)
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                action()
            } catch (error: Exception) {
                onError(error.message ?: error.javaClass.simpleName)
            } catch (error: LinkageError) {
                onError(error.message ?: error.javaClass.simpleName)
            } finally {
                mutable.update { it.copy(busy = false, running = false, canStop = false) }
            }
        }
    }
}

@Composable
private fun BenchScreen(
    state: BenchState,
    selectAsr: (Asr) -> Unit,
    toggleMt: (Boolean) -> Unit,
    selectMtModel: (MtModel) -> Unit,
    toggleConcurrent: (Boolean) -> Unit,
    selectSilence: (Int) -> Unit,
    download: (Asr) -> Unit,
    downloadMt: (MtModel) -> Unit,
    pickWav: () -> Unit,
    runWav: () -> Unit,
    runSample: () -> Unit,
    runMic: () -> Unit,
    stop: () -> Unit,
    goldTranslation: (String) -> Unit,
    export: () -> Unit,
    exportCrash: () -> Unit,
    drawn: (String, Int) -> Unit,
    leaveComparison: () -> Unit,
    notices: () -> String,
) {
    var gold by rememberSaveable { mutableStateOf("") }
    var licenses by rememberSaveable { mutableStateOf(false) }
    if (licenses) {
        AlertDialog(
            onDismissRequest = { licenses = false },
            confirmButton = { TextButton({ licenses = false }) { Text("閉じる") } },
            title = { Text("モデルとライブラリのライセンス") },
            text = { Text(notices(), Modifier.verticalScroll(rememberScrollState())) },
        )
    }
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("みみしおり · Phase 1", style = MaterialTheme.typography.headlineSmall)
            if (!state.busy) TextButton(onClick = leaveComparison) { Text("前の画面に戻る") }
            Text(state.status, color = MaterialTheme.colorScheme.primary)
            RecordingProgress(state)
            if (state.canStop) {
                OutlinedButton(onClick = stop) { Text("入力を止める") }
            } else if (!state.running) {
                if (state.lastRun != null) {
                    Button(onClick = export, enabled = !state.busy) { Text("直近の計測結果をZIPに保存") }
                }
                OutlinedButton(onClick = exportCrash, enabled = !state.busy) { Text("終了診断をZIPに保存") }
            }
            Text("確定英文", style = MaterialTheme.typography.labelLarge)
            val en = state.english
            Text(en?.let { "#${it.id}  ${it.segment.english}" } ?: "—", Modifier.fillMaxWidth().drawWithContent {
                drawContent()
                if (state.running && en != null) drawn("asr_draw", en.id)
            })
            Text("確定日本語訳", style = MaterialTheme.typography.labelLarge)
            val ja = state.japanese
            Text(ja?.let { "#${it.id}  ${it.text}" } ?: "—", Modifier.fillMaxWidth().drawWithContent {
                drawContent()
                if (state.running && ja != null && ja.id > 0) drawn("mt_draw", ja.id)
            })
            if (!state.running) {
                HorizontalDivider()
                Text("1 · モデル", style = MaterialTheme.typography.titleMedium)
                for (asr in Asr.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(state.asr == asr, { selectAsr(asr) }, enabled = !state.busy)
                        val ready = if (asr == Asr.NONE) "" else if (asr in state.available) "（取得済み）" else "（未取得）"
                        Text(asr.label + ready)
                    }
                }
                if (state.asr != Asr.NONE && state.asr !in state.available) {
                    OutlinedButton(onClick = { download(state.asr) }, enabled = !state.busy) { Text("選択したASRを取得") }
                }
                if (state.asr.isWhisper) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("無音確定")
                        listOf(400, 600, 800).forEach { ms ->
                            RadioButton(state.silenceMs == ms, { selectSilence(ms) }, enabled = !state.busy)
                            Text("$ms")
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.translate, toggleMt, enabled = !state.busy && state.asr != Asr.NONE)
                    Text("英日翻訳")
                }
                for (model in MtModel.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(state.mtModel == model, { selectMtModel(model) }, enabled = !state.busy)
                        Text("${model.label}${if (model in state.availableMt) "（取得済み）" else "（未取得）"}")
                    }
                }
                val selectedMtReady = state.mtModel in state.availableMt
                if (!selectedMtReady) {
                    Text("PLaMo Community License · 非商用PoC")
                    OutlinedButton(onClick = { downloadMt(state.mtModel) }, enabled = !state.busy) {
                        Text("${state.mtModel.label}を取得")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.concurrentInference, toggleConcurrent, enabled = !state.busy)
                    Text("英語認識と翻訳を同時実行")
                }
                HorizontalDivider()
                Text("2 · 計測", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = runSample, enabled = !state.busy) { Text("短い固定WAV") }
                    OutlinedButton(onClick = runMic, enabled = !state.busy) { Text("マイク") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = pickWav, enabled = !state.busy) { Text("WAVを選択") }
                    Button(onClick = runWav, enabled = !state.busy && state.wavName != null) { Text("選んだWAVで計測") }
                }
                Text(state.wavName ?: "16 kHz / 16 bit / モノラル PCM")
                if (selectedMtReady) {
                    OutlinedTextField(gold, { gold = it }, Modifier.fillMaxWidth(), enabled = !state.busy,
                        label = { Text("正解英文（ASRを通さず翻訳）") })
                    OutlinedButton(onClick = { goldTranslation(gold) }, enabled = !state.busy && gold.isNotBlank()) {
                        Text("正解英文を翻訳")
                    }
                }
                TextButton(onClick = { licenses = true }, enabled = !state.busy) { Text("モデル・ライセンス情報") }
            }
        }
    }
}
