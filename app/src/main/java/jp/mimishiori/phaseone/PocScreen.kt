package jp.mimishiori.phaseone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun PocScreen(
    state: BenchState,
    stop: () -> Unit,
    playFrom: (Long) -> Unit,
    play: () -> Unit,
    seek: (Long) -> Unit,
    stopPlayback: () -> Unit,
    drawn: (String, Int) -> Unit,
    back: () -> Unit,
    openSettings: () -> Unit,
    renameRecording: (String, String) -> Unit,
    sampleResources: () -> Unit,
) {
    val saved = state.openedRecording
    val draft = state.recordingDraft
    val recordingId = draft?.id ?: saved?.entry?.id
    val recordingTitle = draft?.title ?: saved?.entry?.title.orEmpty()
    val stage = if (state.running) state.liveStage ?: saved?.stage else saved?.stage
    val english = if (state.running) state.liveSubtitles else saved?.english.orEmpty()
    val japanese = if (state.running) state.liveTranslations else saved?.japanese.orEmpty()
    val playbackSample = if (!state.running && state.playbackActive) {
        state.playbackPositionMs * SAMPLE_RATE / 1_000L
    } else null
    var englishFraction by rememberSaveable { mutableFloatStateOf(0.44f) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    if (recordingId != null && renamingId == recordingId) {
        RenameRecordingDialog(recordingId, recordingTitle, onDismiss = { renamingId = null }) { name ->
            renamingId = null
            renameRecording(recordingId, name)
        }
    }
    Scaffold { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecordingHeader("録音・字幕", openSettings, back, enabled = !state.busy)
            Text(
                "処理段階：${stage?.label ?: "—"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val heading = when {
                        state.running && state.recordingSaved -> "録音は保存済み"
                        state.running && state.canStop -> "録音中"
                        state.running -> "録音を確定中"
                        else -> null
                    }
                    if (heading != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.canStop) {
                                Box(Modifier.size(7.dp).background(colorResource(R.color.mimishiori_bookmark), CircleShape))
                            }
                            Text(heading, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text(state.status.replaceFirst("計測", "録音"), style = MaterialTheme.typography.bodySmall)
                    RecordingProgress(state)
                }
                if (state.canStop) OutlinedButton(onClick = stop) { Text("録音を止める") }
            }
            ResourceUsageLine(state, sampleResources, Modifier.fillMaxWidth())
            if (recordingId != null) {
                val name = if (saved != null) recordingName(saved.entry) else recordingTitle.ifEmpty { "名前未設定" }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { renamingId = recordingId }, enabled = draft != null || !state.busy) {
                        Text("名前を変更")
                    }
                }
            }
            state.historyError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!state.running && stage != ProcessingStage.RECORD_ONLY &&
                (english.isNotEmpty() || japanese.isNotEmpty())
            ) {
                Text("字幕をタップすると、その箇所から再生します", style = MaterialTheme.typography.bodySmall)
            }
            val canPlay = !state.running && !state.busy
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                when (stage) {
                    null, ProcessingStage.RECORD_ONLY -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (state.running) {
                                    "録音のみで保存します。文字起こしと翻訳は行いません。"
                                } else {
                                    "この録音は録音のみです。英語・日本語の字幕はありません。"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                    ProcessingStage.ENGLISH_ONLY -> {
                        SubtitlePane(
                            modifier = Modifier.fillMaxSize(), title = "英語", rows = english, live = state.running,
                            canPlay = canPlay, range = false, play = playFrom, drawn = { drawn("asr_draw", it) },
                            followingPlayback = playbackSample != null,
                            activeIndex = playbackSample?.let(english::indexAtSample) ?: -1,
                            emptyText = if (state.running) "確定した英文がここに並びます" else "英文の字幕はありません",
                        )
                    }
                    ProcessingStage.TRANSLATE -> {
                        val handleHeight = 36.dp
                        val density = LocalDensity.current
                        val paneSpacePx = with(density) { (maxHeight - handleHeight).toPx() }.coerceAtLeast(1f)
                        val minFraction = (with(density) { 92.dp.toPx() } / paneSpacePx).coerceIn(0.12f, 0.40f)
                        val limits = minFraction..(1f - minFraction)
                        val split = englishFraction.coerceIn(limits)
                        val drag = rememberDraggableState { delta ->
                            englishFraction = (englishFraction.coerceIn(limits) + delta / paneSpacePx).coerceIn(limits)
                        }
                        Column(Modifier.fillMaxSize()) {
                            SubtitlePane(
                                modifier = Modifier.weight(split), title = "英語", rows = english, live = state.running,
                                canPlay = canPlay, range = false, play = playFrom, drawn = { drawn("asr_draw", it) },
                                followingPlayback = playbackSample != null,
                                activeIndex = playbackSample?.let(english::indexAtSample) ?: -1,
                                emptyText = if (state.running) "確定した英文がここに並びます" else "英文の字幕はありません",
                            )
                            Box(
                                Modifier.fillMaxWidth().height(handleHeight).draggable(drag, Orientation.Vertical).semantics {
                                    contentDescription = "字幕領域の境界"
                                    stateDescription = "英語 ${(split * 100).roundToInt()}%"
                                    progressBarRangeInfo = ProgressBarRangeInfo(split, limits)
                                    setProgress { englishFraction = it.coerceIn(limits); true }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                HorizontalDivider()
                                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
                                    Text("↕ 上下に調整", Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            SubtitlePane(
                                modifier = Modifier.weight(1f - split), title = "日本語", rows = japanese, live = state.running,
                                canPlay = canPlay, range = true, play = playFrom, drawn = { drawn("mt_draw", it) },
                                followingPlayback = playbackSample != null,
                                activeIndex = playbackSample?.let(japanese::indexAtSample) ?: -1,
                                emptyText = if (state.running) "英文がまとまったら翻訳します" else "日本語訳はありません",
                            )
                        }
                    }
                }
            }
            if (!state.running && saved != null) {
                HorizontalDivider()
                PlaybackControls(saved, state.playbackPositionMs, state.playbackActive, canPlay, play, stopPlayback, seek)
            }
        }
    }
}

@Composable
private fun PlaybackControls(
    recording: SavedRecording,
    positionMs: Long,
    active: Boolean,
    enabled: Boolean,
    play: () -> Unit,
    stop: () -> Unit,
    seek: (Long) -> Unit,
) {
    var previewMs by remember(recording.audio) { mutableStateOf<Float?>(null) }
    val durationMs = recording.durationMs
    val displayedMs = previewMs ?: positionMs.toFloat()
    Column {
        Slider(
            value = displayedMs,
            onValueChange = { previewMs = it },
            onValueChangeFinished = {
                previewMs?.let { seek(it.roundToLong()) }
                previewMs = null
            },
            enabled = enabled && durationMs > 0L,
            valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                .semantics { contentDescription = "再生位置" },
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = if (active) stop else play, enabled = enabled) {
                Text(if (active) "停止" else "再生")
            }
            Text(
                "${recordingTime(displayedMs.roundToLong())} / ${recordingTime(durationMs)}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
internal fun RecordingTranslationSettings(
    state: BenchState,
    selectAsr: (Asr) -> Unit,
    selectMtModel: (MtModel) -> Unit,
    toggleConcurrent: (Boolean) -> Unit,
    toggleLoadDisplay: (Boolean) -> Unit,
    close: () -> Unit,
    openComparison: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        confirmButton = { TextButton(onClick = close) { Text("閉じる") } },
        title = { Text("認識・翻訳設定") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("処理段階は「新規翻訳」の準備画面で選びます。ここでは使うモデルを選びます。",
                    style = MaterialTheme.typography.bodySmall)
                Text("英語認識", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    for (model in Asr.entries.filter { it != Asr.NONE }) {
                        ModelOption(model.label, state.recordingAsr == model, model in state.available) { selectAsr(model) }
                    }
                }
                HorizontalDivider()
                Text("日本語翻訳", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    for (model in MtModel.entries) {
                        ModelOption(model.label, state.recordingMtModel == model, model in state.availableMt) { selectMtModel(model) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(state.recordingConcurrent, role = Role.Checkbox,
                        onValueChange = toggleConcurrent).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(state.recordingConcurrent, onCheckedChange = null)
                    Text("英語認識と翻訳を同時実行")
                }
                Text("日本語翻訳までのときだけ使います。端末によって負荷が変わります。設定は次の録音から反映されます。")
                Row(
                    Modifier.fillMaxWidth().toggleable(state.loadDisplay, role = Role.Checkbox,
                        onValueChange = toggleLoadDisplay).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(state.loadDisplay, onCheckedChange = null)
                    Text("負荷表示を常に出す")
                }
                Text("アプリのメモリ・CPUと、端末の空きメモリ・熱状態を準備画面と録音画面に表示します。")
                HorizontalDivider()
                TextButton(onClick = openComparison) { Text("開発用の計測") }
            }
        },
    )
}

@Composable
private fun ModelOption(label: String, selected: Boolean, ready: Boolean, select: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = select).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null)
        Text("$label（${if (ready) "取得済み" else "未取得"}）")
    }
}

@Composable
private fun SubtitlePane(
    modifier: Modifier,
    title: String,
    rows: List<SubtitleRow>,
    live: Boolean,
    canPlay: Boolean,
    range: Boolean,
    play: (Long) -> Unit,
    drawn: (Int) -> Unit,
    followingPlayback: Boolean,
    activeIndex: Int,
    emptyText: String,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(live, rows.size) {
        val lastVisible = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (live && rows.isNotEmpty() && !list.isScrollInProgress && lastVisible >= rows.lastIndex - 1) {
            list.scrollToItem(rows.lastIndex)
        }
    }
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (rows.isNotEmpty() && list.canScrollForward) {
                TextButton(onClick = { scope.launch { list.scrollToItem(rows.lastIndex) } }) { Text("最新へ") }
            }
        }
        if (rows.isEmpty()) {
            Text(emptyText)
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val edgePadding = if (followingPlayback) maxHeight / 2 else 8.dp
                val paddingPx = with(LocalDensity.current) { edgePadding.roundToPx() }
                LaunchedEffect(activeIndex, maxHeight, paddingPx) {
                    if (activeIndex < 0) return@LaunchedEffect
                    var layout = snapshotFlow {
                        list.layoutInfo.takeIf {
                            !list.isScrollInProgress && it.totalItemsCount > activeIndex &&
                                it.beforeContentPadding == paddingPx
                        }
                    }.filterNotNull().first()
                    if (layout.visibleItemsInfo.none { it.index == activeIndex }) {
                        list.scrollToItem(activeIndex)
                        layout = list.layoutInfo
                    }
                    val item = layout.visibleItemsInfo.firstOrNull { it.index == activeIndex } ?: return@LaunchedEffect
                    val itemCenter = item.offset + item.size / 2f
                    val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
                    val delta = itemCenter - viewportCenter
                    if (abs(delta) >= 1f) list.animateScrollBy(delta)
                }
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = edgePadding, bottom = edgePadding, end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        SubtitleBubble(
                            row, index == activeIndex, canPlay, range, play, if (live) drawn else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleBubble(
    row: SubtitleRow,
    highlighted: Boolean,
    canPlay: Boolean,
    range: Boolean,
    play: (Long) -> Unit,
    drawn: ((Int) -> Unit)?,
) {
    Surface(
        onClick = { play(row.startSample) },
        enabled = canPlay,
        modifier = Modifier.fillMaxWidth().semantics { if (highlighted) stateDescription = "再生中の字幕" },
        shape = RoundedCornerShape(topStart = 4.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
        color = if (range) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (highlighted) BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
            else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val start = recordingTime(playbackMs(row.startSample))
            val end = recordingTime(playbackMs(row.endSample))
            Text(if (range) "$start–$end" else start,
                style = MaterialTheme.typography.labelMedium, color = LocalContentColor.current.copy(alpha = 0.75f))
            Text(row.text, Modifier.drawWithContent {
                drawContent()
                drawn?.invoke(row.id)
            }, style = if (range) MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp)
                else MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun RecordingProgress(state: BenchState) {
    if (!state.running || state.recordedSamples == 0L) return
    val recorded = "保存済み ${recordingTime(playbackMs(state.recordedSamples))}"
    val transcribed = state.transcribedSamples?.let { "文字起こし処理済み ${recordingTime(playbackMs(it))}" }
    Text(listOfNotNull(recorded, transcribed).joinToString("　"), style = MaterialTheme.typography.bodySmall)
}

internal fun recordingTime(positionMs: Long): String {
    val seconds = positionMs / 1_000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
