package jp.mimishiori.phaseone

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun RecordingHome(
    state: BenchState,
    newTranslation: () -> Unit,
    openRecording: (RecordingEntry) -> Unit,
    renameRecording: (String, String) -> Unit,
    deleteRecording: (RecordingEntry) -> Unit,
    openSettings: () -> Unit,
) {
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    state.recordings.firstOrNull { it.id == renamingId }?.let { entry ->
        RenameRecordingDialog(entry.id, entry.title, onDismiss = { renamingId = null }) { name ->
            renamingId = null
            renameRecording(entry.id, name)
        }
    }
    state.recordings.firstOrNull { it.id == deletingId }?.let { entry ->
        DeleteRecordingDialog(entry, onDismiss = { deletingId = null }) {
            deletingId = null
            deleteRecording(entry)
        }
    }
    Scaffold { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RecordingHeader("みみしおり", openSettings, enabled = !state.busy)
            Button(newTranslation, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("新規翻訳を開始") }
            Text("録音一覧", style = MaterialTheme.typography.titleLarge)
            state.historyError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.recordings.isEmpty()) {
                Text(if (state.recordingsLoading) "録音を読み込み中" else "まだ保存した録音はありません")
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.recordings, key = RecordingEntry::id) { entry ->
                        RecordingCard(
                            entry, enabled = !state.busy && !state.recordingsLoading,
                            open = { openRecording(entry) },
                            rename = { renamingId = entry.id },
                            delete = { deletingId = entry.id },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingCard(entry: RecordingEntry, enabled: Boolean, open: () -> Unit, rename: () -> Unit, delete: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedCard(
            modifier = Modifier.fillMaxWidth().combinedClickable(
                enabled = enabled, role = Role.Button, onClick = open,
                onLongClickLabel = "名前の変更・削除", onLongClick = { menuOpen = true },
            ),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(recordingName(entry), style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                if (entry.title.isNotEmpty()) Text(recordingDate(entry), style = MaterialTheme.typography.bodySmall)
                val type = when (entry.source) {
                    "", "microphone" -> "録音"
                    else -> "計測：${entry.source}"
                }
                Text("$type　${recordingTime(entry.durationMs)}　日本語訳 ${entry.translationCount}件",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text("名前を変更") }, onClick = { menuOpen = false; rename() })
            DropdownMenuItem(text = { Text("削除", color = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; delete() })
        }
    }
}

@Composable
internal fun RenameRecordingDialog(id: String, title: String, onDismiss: () -> Unit, save: (String) -> Unit) {
    var name by rememberSaveable(id) { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("名前を変更") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it }, label = { Text("名前") },
                supportingText = { Text("空欄にすると録音日時を表示します") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
        confirmButton = { TextButton(onClick = { save(name) }) { Text("保存") } },
    )
}

@Composable
private fun DeleteRecordingDialog(entry: RecordingEntry, onDismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("録音を削除しますか？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(recordingName(entry), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("この録音の元音声と英語・日本語の字幕を削除します。元に戻せません。")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
        confirmButton = {
            TextButton(onClick = confirm, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("削除")
            }
        },
    )
}

@Composable
internal fun RecordingPreparation(
    state: BenchState,
    record: () -> Unit,
    back: () -> Unit,
    openSettings: () -> Unit,
    download: (Asr) -> Unit,
    downloadMt: (MtModel) -> Unit,
) {
    val englishReady = state.recordingAsr in state.available
    val mtReady = state.recordingMtModel in state.availableMt
    Scaffold { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RecordingHeader("新規翻訳", openSettings, back, enabled = !state.busy)
            Text(state.status)
            Text("英語認識：${state.recordingAsr.label}（${if (englishReady) "取得済み" else "未取得"}）")
            Text("日本語翻訳：${state.recordingMtModel.label}（${if (mtReady) "取得済み" else "未取得"}）")
            if (!englishReady) {
                OutlinedButton(onClick = { download(state.recordingAsr) }, enabled = !state.busy) {
                    Text("英語認識モデルを取得")
                }
            }
            if (!mtReady) {
                OutlinedButton(onClick = { downloadMt(state.recordingMtModel) }, enabled = !state.busy) {
                    Text("${state.recordingMtModel.label}を取得")
                }
            }
            if (!englishReady || !mtReady) Text("モデルが未取得でも録音できます。")
            Button(record, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("録音を始める") }
        }
    }
}

@Composable
internal fun RecordingHeader(title: String, openSettings: () -> Unit, back: (() -> Unit)? = null, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) TextButton(onClick = back, enabled = enabled) { Text("戻る") }
            Text(title, style = MaterialTheme.typography.headlineSmall)
        }
        TextButton(onClick = openSettings, enabled = enabled) { Text("設定") }
    }
}

@Composable
internal fun recordingName(entry: RecordingEntry): String =
    if (entry.title.isNotEmpty()) entry.title else recordingDate(entry)

@Composable
private fun recordingDate(entry: RecordingEntry): String = remember(entry.id) {
    entry.startedAtMs?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        ?: "日時不明"
}
