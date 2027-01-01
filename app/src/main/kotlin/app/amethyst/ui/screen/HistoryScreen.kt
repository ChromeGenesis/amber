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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.settings.WritingStyle
import app.amethyst.core.text.ChatCleanup
import app.amethyst.core.text.ReviewReport
import app.amethyst.data.DictationEntry
import app.amethyst.data.EntryStatus
import app.amethyst.ui.AmberIcons
import app.amethyst.ui.Hint
import app.amethyst.ui.PageGutter
import app.amethyst.ui.SectionCard
import app.amethyst.ui.TimeFormats
import app.amethyst.ui.Waveform
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.AmberShapes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Playback state for the loaded recording, kept apart so only its card follows the clock. */
private class HistoryPlayback {
    var playingId by mutableStateOf<String?>(null)
    var playing by mutableStateOf(false)
    var player by mutableStateOf<MediaPlayer?>(null)
    var progressMs by mutableStateOf(0)
    var durationMs by mutableStateOf(0)
}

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
    val loaded by graph.dictationStore.loaded.collectAsStateWithLifecycle()
    val storageBytes by graph.dictationStore.storageBytes.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playback = remember { HistoryPlayback() }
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

    // Opening History is a second chance for the queue: a stale transcribing entry (its
    // worker stopped mid-upload) is reclaimed by the next worker pass, which pending work
    // alone may not trigger for a while.
    LaunchedEffect(Unit) { graph.dictationQueue.schedule() }
    // Legacy recordings get their waveform once, streamed off the main thread.
    LaunchedEffect(Unit) { graph.dictationStore.backfillPeaks() }

    fun stopPlayback() {
        playback.player?.release()
        playback.player = null
        playback.playingId = null
        playback.playing = false
        playback.progressMs = 0
        playback.durationMs = 0
    }

    fun copy(text: String) {
        if (text.isBlank()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Amber", text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        Toast.makeText(context, R.string.queue_ready_copied, Toast.LENGTH_SHORT).show()
    }

    /** Starts, pauses or seeks the entry's recording; [seek] is a 0..1 fraction. */
    fun play(entry: DictationEntry, seek: Float? = null) {
        val current = playback.player
        if (playback.playingId == entry.id && current != null) {
            if (seek != null) {
                val totalDuration = playback.durationMs
                val target = (seek * totalDuration).toInt().coerceIn(0, totalDuration.coerceAtLeast(0))
                current.seekTo(target)
                playback.progressMs = target
                if (!current.isPlaying) current.start()
            } else if (current.isPlaying) {
                current.pause()
            } else {
                current.start()
            }
            playback.playing = current.isPlaying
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
                playback.progressMs = target
            }
            next.start()
            playback.player = next
            playback.playingId = entry.id
            playback.playing = true
            playback.durationMs = total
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
    LaunchedEffect(playback.playingId, playback.player) {
        while (playback.player != null) {
            val current = playback.player
            if (current != null) {
                playback.progressMs = runCatching { current.currentPosition }.getOrDefault(playback.progressMs)
            }
            delay(250)
        }
    }

    DisposableEffect(Unit) {
        onDispose { playback.player?.release() }
    }

    val storage = remember(storageBytes, context) {
        Formatter.formatShortFileSize(context, storageBytes)
    }
    val visible = remember(entries, query) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                entry.text.contains(needle, ignoreCase = true) ||
                    entry.rawText.contains(needle, ignoreCase = true)
            }
        }
    }
    val pending = remember(entries) { entries.count { it.waiting } }
    val hasFinished = remember(entries) { entries.any { it.finished } }

    if (!loaded) {
        // The index is still being read: show neither "no dictations" nor stale storage.
        Box(modifier.fillMaxSize())
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 32.dp),
        ) {
            if (entries.isEmpty()) {
                item(key = "empty") {
                    SectionCard(title = stringResource(R.string.history_title)) {
                        Text(stringResource(R.string.history_empty_title), style = MaterialTheme.typography.titleMedium, color = AmberPalette.Text)
                        Hint(stringResource(R.string.history_empty_text))
                    }
                }
            } else {
                item(key = "search") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.history_search_hint)) },
                        singleLine = true,
                        shape = AmberShapes.Inner,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item(key = "header") {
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
                                if (hasFinished) {
                                    IconButton(onClick = { confirmClear = true }) {
                                        Icon(AmberIcons.DeleteSweep, contentDescription = stringResource(R.string.history_clear), tint = AmberPalette.Muted)
                                    }
                                }
                            }
                        },
                    ) {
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
                }
                if (visible.isEmpty()) {
                    item(key = "no-match") {
                        SectionCard(title = null) {
                            Text(
                                stringResource(R.string.history_search_none, query.trim()),
                                style = MaterialTheme.typography.bodyLarge,
                                color = AmberPalette.Muted,
                            )
                        }
                    }
                }
                items(visible, key = { it.id }) { entry ->
                    HistoryEntryCard(
                        entry = entry,
                        selecting = selecting,
                        selected = entry.id in selected,
                        rawShown = entry.id in shownRaw,
                        onToggleRaw = {
                            shownRaw = if (entry.id in shownRaw) shownRaw - entry.id else shownRaw + entry.id
                        },
                        onToggleSelect = { toggle(entry) },
                        playback = playback,
                        onPlay = { seek -> play(entry, seek) },
                        onCopy = { text -> copy(text) },
                        onRemoveAudio = { removeAudioId = entry.id },
                        onRetry = {
                            if (entry.status == EntryStatus.DONE) stopPlayback()
                            scope.launch {
                                graph.dictationStore.retry(entry.id)
                                graph.dictationQueue.schedule()
                            }
                        },
                        onDelete = { confirmDeleteId = entry.id },
                    )
                }
            }
        }
    }

    if (showExport) {
        val settings by graph.settings.collectAsStateWithLifecycle()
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
                    if (playback.playingId == id) stopPlayback()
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
                    if (playback.playingId in ids) stopPlayback()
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
                    if (playback.playingId == id) stopPlayback()
                    scope.launch { graph.dictationStore.deleteAudio(id) }
                }) { Text(stringResource(R.string.history_remove_audio), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { removeAudioId = null }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }
}

@Composable
private fun HistoryEntryCard(
    entry: DictationEntry,
    selecting: Boolean,
    selected: Boolean,
    rawShown: Boolean,
    onToggleRaw: () -> Unit,
    onToggleSelect: () -> Unit,
    playback: HistoryPlayback,
    onPlay: (Float?) -> Unit,
    onCopy: (String) -> Unit,
    onRemoveAudio: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    SectionCard(
        title = TimeFormats.dateTime(entry.createdAt),
        subtitle = statusText(entry),
        modifier = if (selecting) Modifier.clickable(onClick = onToggleSelect) else Modifier,
        trailing = if (selecting) {
            {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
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
                    TextButton(onClick = onToggleRaw) {
                        Text(
                            stringResource(if (rawShown) R.string.history_hide_raw else R.string.history_show_raw),
                            style = MaterialTheme.typography.labelLarge,
                            color = AmberPalette.Primary,
                        )
                    }
                    if (rawShown) {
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
                        // Only shown with the text it copies, so the action is never a guess.
                        TextButton(
                            onClick = { onCopy(entry.rawText) },
                            contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Icon(
                                AmberIcons.Copy,
                                contentDescription = null,
                                tint = AmberPalette.Primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.history_copy_raw),
                                style = MaterialTheme.typography.labelLarge,
                                color = AmberPalette.Primary,
                            )
                        }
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
                    playback.playingId != entry.id -> stringResource(R.string.history_play)
                    playback.playing -> stringResource(R.string.history_pause)
                    else -> stringResource(R.string.history_resume)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onPlay(null) }, modifier = Modifier.size(44.dp)) {
                        Icon(
                            if (playback.playingId == entry.id && playback.playing) AmberIcons.Pause else AmberIcons.Play,
                            contentDescription = playLabel,
                            tint = AmberPalette.Primary,
                        )
                    }
                    Waveform(
                        peaks = entry.peaks,
                        progress = if (playback.playingId == entry.id && playback.durationMs > 0) {
                            playback.progressMs.toFloat() / playback.durationMs
                        } else {
                            0f
                        },
                        onSeek = { onPlay(it) },
                        contentDescription = stringResource(R.string.history_seek),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .padding(horizontal = 6.dp),
                    )
                    if (entry.finished) {
                        IconButton(onClick = onRemoveAudio, modifier = Modifier.size(44.dp)) {
                            Icon(AmberIcons.MusicOff, contentDescription = stringResource(R.string.history_remove_audio), tint = AmberPalette.Muted)
                        }
                    }
                }
                if (playback.playingId == entry.id && playback.durationMs > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(formatDuration(playback.progressMs.toLong()), style = MaterialTheme.typography.labelSmall, color = AmberPalette.Muted)
                        Spacer(Modifier.weight(1f))
                        Text(formatDuration(playback.durationMs.toLong()), style = MaterialTheme.typography.labelSmall, color = AmberPalette.Muted)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (entry.text.isNotBlank()) {
                    IconButton(onClick = { onCopy(entry.text) }, modifier = Modifier.size(44.dp)) {
                        Icon(AmberIcons.Copy, contentDescription = stringResource(R.string.history_copy), tint = AmberPalette.Primary)
                    }
                }
                if (entry.audioFile.isNotBlank()) {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            AmberIcons.Replay,
                            contentDescription = stringResource(
                                if (entry.status == EntryStatus.DONE) R.string.history_retranscribe else R.string.history_retry,
                            ),
                            tint = AmberPalette.Primary,
                        )
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
                    Icon(AmberIcons.Delete, contentDescription = stringResource(R.string.history_delete), tint = AmberPalette.Error)
                }
            }
        }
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
                    whenText = TimeFormats.dateTime(entry.createdAt),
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
