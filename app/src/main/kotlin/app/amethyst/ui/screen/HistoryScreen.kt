package app.amethyst.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.MediaPlayer
import android.os.PersistableBundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.amethyst.Graph
import app.amethyst.R
import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.audio.WaveformPeaks
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.settings.WritingStyle
import app.amethyst.core.text.ChatCleanup
import app.amethyst.core.text.ReviewReport
import app.amethyst.data.DictationEntry
import app.amethyst.data.DictationStore
import app.amethyst.data.EntryStatus
import app.amethyst.ui.AmberIcons
import app.amethyst.ui.Hint
import app.amethyst.ui.SectionCard
import app.amethyst.ui.Waveform
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.AmberShapes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The durable side of dictation: what was said, when, and the recording itself. Waiting
 * entries stay here until the queue can transcribe them; finished ones are pruned by
 * [app.amethyst.data.DictationStore] when the store grows past its limits.
 *
 * A recording belongs to its entry, but not to its text: it plays on its own (also while the
 * text is still being written, or when there is no text), and a finished entry can keep its
 * text while the audio is removed. The waveform seeks; the actions are icons.
 */
@Composable
fun HistoryScreen(graph: Graph, modifier: Modifier = Modifier) {
    val entries by graph.dictationStore.entries.collectAsStateWithLifecycle()
    val settings by graph.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playingId by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var progressMs by remember { mutableStateOf(0) }
    var durationMs by remember { mutableStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var removeAudioId by remember { mutableStateOf<String?>(null) }
    var showExport by remember { mutableStateOf(false) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) app.amethyst.dictation.AudioImportState.start(graph, context, uri)
    }
    var query by remember { mutableStateOf("") }
    var shownRaw by remember { mutableStateOf<Set<String>>(emptySet()) }
    val waveforms = remember { mutableStateMapOf<String, List<Float>>() }

    // Opening History is a second chance for the queue: a stale transcribing entry (its
    // worker stopped mid-upload) is reclaimed by the next worker pass, which pending work
    // alone may not trigger for a while.
    LaunchedEffect(Unit) { graph.dictationQueue.schedule() }

    fun stopPlayback() {
        player?.release()
        player = null
        playingId = null
        playing = false
        progressMs = 0
        durationMs = 0
    }

    fun copy(entry: DictationEntry) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Amber", entry.text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        Toast.makeText(context, R.string.history_status_copied, Toast.LENGTH_SHORT).show()
    }

    /** Starts, pauses or seeks the entry's recording; [seek] is a 0..1 fraction. */
    fun play(entry: DictationEntry, seek: Float? = null) {
        val current = player
        if (playingId == entry.id && current != null) {
            if (seek != null) {
                val target = (seek * durationMs).toInt().coerceIn(0, durationMs.coerceAtLeast(0))
                current.seekTo(target)
                progressMs = target
                if (!current.isPlaying) current.start()
            } else if (current.isPlaying) {
                current.pause()
            } else {
                current.start()
            }
            playing = current.isPlaying
            return
        }
        stopPlayback()
        if (entry.audioFile.isBlank()) return
        val file = graph.dictationStore.audioFile(entry)
        if (!file.exists()) {
            Toast.makeText(context, R.string.queue_audio_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val next = MediaPlayer()
        try {
            next.setDataSource(file.absolutePath)
            next.setOnCompletionListener { stopPlayback() }
            next.setOnErrorListener { failed, _, _ ->
                stopPlayback()
                failed.release()
                true
            }
            next.prepare()
            val total = next.duration.coerceAtLeast(0)
            if (seek != null && total > 0) {
                val target = (seek * total).toInt().coerceIn(0, total)
                next.seekTo(target)
                progressMs = target
            }
            next.start()
            player = next
            playingId = entry.id
            playing = true
            durationMs = total
        } catch (e: Exception) {
            next.release()
            Toast.makeText(context, R.string.history_play_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun startSelecting() {
        stopPlayback()
        selecting = true
        selected = emptySet()
    }

    fun stopSelecting() {
        selecting = false
        selected = emptySet()
    }

    fun toggle(entry: DictationEntry) {
        selected = if (entry.id in selected) selected - entry.id else selected + entry.id
    }

    // The position of the loaded recording, while one is loaded - paused or playing.
    LaunchedEffect(playingId, player) {
        while (player != null) {
            progressMs = runCatching { player?.currentPosition ?: progressMs }.getOrDefault(progressMs)
            delay(250)
        }
    }

    DisposableEffect(Unit) {
        onDispose { player?.release() }
    }

    SubPage(modifier) {
        if (entries.isEmpty()) {
            SectionCard(title = stringResource(R.string.history_title)) {
                Text(stringResource(R.string.history_empty_title), style = MaterialTheme.typography.titleMedium, color = AmberPalette.Text)
                Hint(stringResource(R.string.history_empty_text))
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.history_search_hint)) },
                singleLine = true,
                shape = AmberShapes.Inner,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            val needle = query.trim().lowercase()
            val visible = if (needle.isEmpty()) {
                entries
            } else {
                entries.filter { needle in it.text.lowercase() || needle in it.rawText.lowercase() }
            }
            val pending = entries.count { it.waiting }
            SectionCard(
                title = stringResource(R.string.history_title),
                trailing = {
                    if (selecting) {
                        IconButton(onClick = { stopSelecting() }) {
                            Icon(AmberIcons.Close, contentDescription = stringResource(R.string.cancel), tint = AmberPalette.Muted)
                        }
                    } else {
                        IconButton(onClick = { showExport = true }) {
                            Icon(AmberIcons.Download, contentDescription = stringResource(R.string.history_export), tint = AmberPalette.Primary)
                        }
                        IconButton(onClick = { startSelecting() }) {
                            Icon(AmberIcons.Checklist, contentDescription = stringResource(R.string.history_select), tint = AmberPalette.Primary)
                        }
                        if (entries.any { it.finished }) {
                            IconButton(onClick = { confirmClear = true }) {
                                Icon(AmberIcons.DeleteSweep, contentDescription = stringResource(R.string.history_clear), tint = AmberPalette.Muted)
                            }
                        }
                    }
                },
            ) {
                val storage = Formatter.formatShortFileSize(context, graph.dictationStore.storageBytes())
                Text(stringResource(R.string.history_storage, storage), color = AmberPalette.Muted, style = MaterialTheme.typography.bodySmall)
                if (pending > 0) {
                    Text(stringResource(R.string.history_pending, pending), color = AmberPalette.Primary, style = MaterialTheme.typography.bodySmall)
                }
                if (!selecting) {
                    TextButton(onClick = { importPicker.launch("audio/*") }) {
                        Text(stringResource(R.string.history_import), color = AmberPalette.Primary)
                    }
                }
                if (selecting) {
                    Text(
                        stringResource(R.string.history_selected, selected.size),
                        color = AmberPalette.Primary,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { selected = entries.filter { it.finished }.mapTo(HashSet()) { it.id } },
                        ) {
                            Icon(AmberIcons.DoneAll, contentDescription = stringResource(R.string.history_select_finished), tint = AmberPalette.Primary)
                        }
                        IconButton(
                            enabled = selected.isNotEmpty(),
                            onClick = { confirmDeleteSelected = true },
                        ) {
                            Icon(
                                AmberIcons.Delete,
                                contentDescription = stringResource(R.string.history_delete_selected),
                                tint = if (selected.isNotEmpty()) AmberPalette.Error else AmberPalette.Muted,
                            )
                        }
                    }
                }
            }

            if (visible.isEmpty()) {
                SectionCard(title = null) {
                    Text(
                        stringResource(R.string.history_search_none, query.trim()),
                        style = MaterialTheme.typography.bodyLarge,
                        color = AmberPalette.Muted,
                    )
                }
            }

            visible.forEach { entry ->
                key(entry.id) {
                    val peaks = entry.peaks.ifEmpty { waveforms[entry.id].orEmpty() }
                    // Entries from before the waveform was stored get theirs once, from the WAV,
                    // then it is kept in the index like a new entry's.
                    LaunchedEffect(entry.id, entry.audioFile, entry.peaks.isEmpty()) {
                        if (entry.peaks.isEmpty() && entry.audioFile.isNotBlank() && entry.id !in waveforms) {
                            val computed = withContext(Dispatchers.IO) {
                                runCatching {
                                    val file = graph.dictationStore.audioFile(entry)
                                    if (!file.exists()) emptyList() else WaveformPeaks.peaks(PcmAudio.fromWav(file.readBytes()))
                                }.getOrDefault(emptyList())
                            }
                            if (computed.isNotEmpty()) {
                                waveforms[entry.id] = computed
                                graph.dictationStore.savePeaks(entry.id, computed)
                            }
                        }
                    }

                    SectionCard(
                        title = formatDate(entry.createdAt),
                        subtitle = statusText(entry),
                        modifier = if (selecting) Modifier.clickable { toggle(entry) } else Modifier,
                        trailing = if (selecting) {
                            {
                                Checkbox(
                                    checked = entry.id in selected,
                                    onCheckedChange = { toggle(entry) },
                                )
                            }
                        } else {
                            null
                        },
                    ) {
                        if (entry.status == EntryStatus.DONE) {
                            if (entry.text.isBlank()) {
                                Hint(stringResource(R.string.history_no_speech))
                            } else {
                                // Long dictations stay a short preview until asked for; the toggle
                                // only appears when some of the text is actually hidden.
                                CollapsibleText(
                                    text = entry.text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = AmberPalette.Text,
                                    collapsedLines = 4,
                                )
                                // What the cleanup changed, on one tap: the text as recognized.
                                if (entry.rawText.isNotBlank() && entry.rawText != entry.text) {
                                    TextButton(onClick = {
                                        shownRaw = if (entry.id in shownRaw) shownRaw - entry.id else shownRaw + entry.id
                                    }) {
                                        Text(
                                            stringResource(if (entry.id in shownRaw) R.string.history_hide_raw else R.string.history_show_raw),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = AmberPalette.Primary,
                                        )
                                    }
                                    if (entry.id in shownRaw) {
                                        CollapsibleText(
                                            text = entry.rawText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = AmberPalette.Muted,
                                            collapsedLines = 6,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(AmberShapes.Inner)
                                                .background(AmberPalette.Elevated)
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                        )
                                    }
                                }
                            }
                        } else if (entry.status == EntryStatus.FAILED) {
                            Hint(entry.error ?: stringResource(R.string.history_failed))
                        } else {
                            Hint(stringResource(if (entry.status == EntryStatus.TRANSCRIBING) R.string.history_transcribing else R.string.history_waiting))
                        }
                        if (entry.finished && entry.audioFile.isBlank()) {
                            Hint(stringResource(R.string.history_audio_gone))
                        }

                        if (!selecting) {
                            if (entry.audioFile.isNotBlank()) {
                                val playLabel = when {
                                    playingId != entry.id -> stringResource(R.string.history_play)
                                    playing -> stringResource(R.string.history_pause)
                                    else -> stringResource(R.string.history_resume)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(onClick = { play(entry) }, modifier = Modifier.size(44.dp)) {
                                        Icon(
                                            if (playingId == entry.id && playing) AmberIcons.Pause else AmberIcons.Play,
                                            contentDescription = playLabel,
                                            tint = AmberPalette.Primary,
                                        )
                                    }
                                    Waveform(
                                        peaks = peaks,
                                        progress = if (playingId == entry.id && durationMs > 0) progressMs.toFloat() / durationMs else 0f,
                                        onSeek = { play(entry, it) },
                                        contentDescription = stringResource(R.string.history_seek),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .padding(horizontal = 6.dp),
                                    )
                                    if (entry.finished) {
                                        IconButton(onClick = { removeAudioId = entry.id }, modifier = Modifier.size(44.dp)) {
                                            Icon(AmberIcons.MusicOff, contentDescription = stringResource(R.string.history_remove_audio), tint = AmberPalette.Muted)
                                        }
                                    }
                                }
                                if (playingId == entry.id && durationMs > 0) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(formatDuration(progressMs.toLong()), style = MaterialTheme.typography.labelSmall, color = AmberPalette.Muted)
                                        Spacer(Modifier.weight(1f))
                                        Text(formatDuration(durationMs.toLong()), style = MaterialTheme.typography.labelSmall, color = AmberPalette.Muted)
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (entry.text.isNotBlank()) {
                                    IconButton(onClick = { copy(entry) }, modifier = Modifier.size(44.dp)) {
                                        Icon(AmberIcons.Copy, contentDescription = stringResource(R.string.history_copy), tint = AmberPalette.Primary)
                                    }
                                }
                                // The text as recognized, back into its field (or onto the
                                // clipboard when the field is gone) - the undo of a cleanup
                                // the speaker did not want, without transcribing again.
                                if (entry.status == EntryStatus.DONE && entry.rawText.isNotBlank() && entry.rawText != entry.text) {
                                    IconButton(
                                        onClick = {
                                            stopPlayback()
                                            scope.launch { graph.dictation.deliverQueued(entry, entry.rawText) }
                                        },
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Icon(AmberIcons.TextFields, contentDescription = stringResource(R.string.history_insert_raw), tint = AmberPalette.Primary)
                                    }
                                }
                                if ((entry.status == EntryStatus.PENDING || entry.status == EntryStatus.FAILED) && entry.audioFile.isNotBlank()) {
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                graph.dictationStore.retry(entry.id)
                                                graph.dictationQueue.schedule()
                                            }
                                        },
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Icon(AmberIcons.Replay, contentDescription = stringResource(R.string.history_retry), tint = AmberPalette.Primary)
                                    }
                                } else if (entry.status == EntryStatus.DONE && entry.audioFile.isNotBlank()) {
                                    IconButton(
                                        onClick = {
                                            stopPlayback()
                                            scope.launch {
                                                graph.dictationStore.retry(entry.id)
                                                graph.dictationQueue.schedule()
                                            }
                                        },
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Icon(AmberIcons.Replay, contentDescription = stringResource(R.string.history_retranscribe), tint = AmberPalette.Primary)
                                    }
                                }
                                IconButton(onClick = { confirmDeleteId = entry.id }, modifier = Modifier.size(44.dp)) {
                                    Icon(AmberIcons.Delete, contentDescription = stringResource(R.string.history_delete), tint = AmberPalette.Error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExport) {
        val report = remember(settings, entries) { buildReviewReport(settings, entries) }
        AlertDialog(
            onDismissRequest = { showExport = false },
            containerColor = AmberPalette.Surface,
            shape = AmberShapes.Card,
            title = { Text(stringResource(R.string.history_export_title), color = AmberPalette.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Hint(stringResource(R.string.history_export_note))
                    Text(
                        report,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
                        color = AmberPalette.Text,
                        modifier = Modifier
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState())
                            .fillMaxWidth()
                            .clip(AmberShapes.Inner)
                            .background(AmberPalette.Elevated)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    if (clipboard != null) {
                        val clip = ClipData.newPlainText("Amber", report)
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, R.string.history_export_copied, Toast.LENGTH_SHORT).show()
                    }
                    showExport = false
                }) { Text(stringResource(R.string.history_export_copy), color = AmberPalette.Primary) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        context.startActivity(Intent.createChooser(send, context.getString(R.string.history_export_title)))
                        showExport = false
                    }) { Text(stringResource(R.string.history_export_share), color = AmberPalette.Primary) }
                    TextButton(onClick = { showExport = false }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
                }
            },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = AmberPalette.Surface,
            title = { Text(stringResource(R.string.history_clear_title), color = AmberPalette.Text) },
            text = { Hint(stringResource(R.string.history_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    stopPlayback()
                    scope.launch { graph.dictationStore.clearCompleted() }
                }) { Text(stringResource(R.string.clear), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }

    confirmDeleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            containerColor = AmberPalette.Surface,
            title = { Text(stringResource(R.string.history_delete_title), color = AmberPalette.Text) },
            text = { Hint(stringResource(R.string.history_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteId = null
                    if (playingId == id) stopPlayback()
                    if (removeAudioId == id) removeAudioId = null
                    scope.launch { graph.dictationStore.delete(id) }
                }) { Text(stringResource(R.string.delete), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteId = null }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }

    if (confirmDeleteSelected) {
        val ids = selected
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            containerColor = AmberPalette.Surface,
            title = { Text(stringResource(R.string.history_delete_selected_title), color = AmberPalette.Text) },
            text = { Hint(stringResource(R.string.history_delete_selected_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSelected = false
                    if (playingId in ids) stopPlayback()
                    stopSelecting()
                    scope.launch { graph.dictationStore.delete(ids) }
                }) { Text(stringResource(R.string.delete), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }

    removeAudioId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeAudioId = null },
            containerColor = AmberPalette.Surface,
            title = { Text(stringResource(R.string.history_remove_audio_title), color = AmberPalette.Text) },
            text = { Hint(stringResource(R.string.history_remove_audio_text)) },
            confirmButton = {
                TextButton(onClick = {
                    removeAudioId = null
                    if (playingId == id) stopPlayback()
                    scope.launch { graph.dictationStore.deleteAudio(id) }
                }) { Text(stringResource(R.string.history_remove_audio), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { removeAudioId = null }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }
}

/**
 * Text that stays a readable preview in a list: [collapsedLines] lines until the reader taps
 * "Show more", and the toggle only exists when the text does not fit. Expansion is kept per
 * text across rotations and while scrolling.
 */
@Composable
private fun CollapsibleText(
    text: String,
    style: TextStyle,
    color: Color,
    collapsedLines: Int,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
            onTextLayout = { layout ->
                if (!expanded) {
                    val more = layout.hasVisualOverflow || layout.lineCount > collapsedLines
                    if (more != overflows) overflows = more
                }
            },
        )
        if (overflows || expanded) {
            TextButton(
                onClick = {
                    if (expanded) overflows = true
                    expanded = !expanded
                },
                contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    stringResource(if (expanded) R.string.history_show_less else R.string.history_show_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = AmberPalette.Primary,
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    if (expanded) AmberIcons.ExpandLess else AmberIcons.ExpandMore,
                    contentDescription = null,
                    tint = AmberPalette.Primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun statusText(entry: DictationEntry): String = when (entry.status) {
    EntryStatus.PENDING -> stringResource(R.string.history_waiting)
    EntryStatus.TRANSCRIBING -> stringResource(R.string.history_transcribing)
    EntryStatus.FAILED -> stringResource(R.string.history_failed)
    EntryStatus.DONE -> {
        val outcome = stringResource(
            when {
                entry.inserted -> R.string.history_status_inserted
                entry.copied -> R.string.history_status_copied
                else -> R.string.history_status_saved
            },
        )
        "${formatDuration(entry.durationMs)} · $outcome"
    }
}

private fun formatDuration(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
}

private fun formatDate(millis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

/**
 * The review report (see [ReviewReport] for its wording): the prompt as sent, then every
 * finished dictation as a raw/cleaned pair, oldest first. One paste into a strong model.
 */
private fun buildReviewReport(settings: AmethystSettings, entries: List<DictationEntry>): String {
    val prompt = ChatCleanup.systemPrompt(
        WritingStyle.AS_SPOKEN,
        null,
        settings.cleanupInstruction,
        dictionary = settings.personalDictionary,
        systemPromptOverride = settings.systemPromptOverride,
    )
    val engines = settings.engines.associateBy { it.id }
    val finished = entries.filter { it.finished }
    val waiting = entries.size - finished.size
    return buildString {
        append(ReviewReport.header(prompt, finished.size))
        finished.asReversed().forEachIndexed { at, entry ->
            append(
                ReviewReport.block(
                    n = at + 1,
                    whenText = formatDate(entry.createdAt),
                    engine = entry.engineId?.let { engines[it]?.displayName ?: it },
                    model = entry.modelId?.takeIf { it.isNotBlank() },
                    status = entry.status.name,
                    raw = entry.rawText,
                    cleaned = entry.text,
                    error = entry.error,
                ),
            )
        }
        if (waiting > 0) append(ReviewReport.waitingLine(waiting))
    }
}
