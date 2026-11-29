package app.amethyst.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.media.MediaPlayer
import android.os.PersistableBundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.amethyst.Graph
import app.amethyst.R
import app.amethyst.data.DictationEntry
import app.amethyst.data.EntryStatus
import app.amethyst.ui.DangerAction
import app.amethyst.ui.GhostButton
import app.amethyst.ui.Hint
import app.amethyst.ui.SectionCard
import app.amethyst.ui.theme.AmberPalette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * The durable side of dictation: what was said, when, and the recording itself. Waiting
 * entries stay here until the queue can transcribe them; finished ones are pruned by
 * [app.amethyst.data.DictationStore] when the store grows past its limits.
 */
@Composable
fun HistoryScreen(graph: Graph, modifier: Modifier = Modifier) {
    val entries by graph.dictationStore.entries.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playingId by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    fun stopPlayback() {
        player?.release()
        player = null
        playingId = null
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

    fun play(entry: DictationEntry) {
        if (playingId == entry.id) {
            stopPlayback()
            return
        }
        val file = graph.dictationStore.audioFile(entry)
        if (!file.exists()) {
            Toast.makeText(context, R.string.queue_audio_missing, Toast.LENGTH_SHORT).show()
            return
        }
        stopPlayback()
        val next = MediaPlayer()
        try {
            next.setDataSource(file.absolutePath)
            next.setOnCompletionListener {
                playingId = null
                player = null
                it.release()
            }
            next.setOnErrorListener { failed, _, _ ->
                playingId = null
                player = null
                failed.release()
                true
            }
            next.prepare()
            next.start()
            player = next
            playingId = entry.id
        } catch (e: Exception) {
            next.release()
            Toast.makeText(context, R.string.history_play_failed, Toast.LENGTH_SHORT).show()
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
            val pending = entries.count { it.waiting }
            SectionCard(title = stringResource(R.string.history_title)) {
                val storage = Formatter.formatShortFileSize(context, graph.dictationStore.storageBytes())
                Text(stringResource(R.string.history_storage, storage), color = AmberPalette.Muted, style = MaterialTheme.typography.bodySmall)
                if (pending > 0) {
                    Text(stringResource(R.string.history_pending, pending), color = AmberPalette.Primary, style = MaterialTheme.typography.bodySmall)
                }
                Hint(stringResource(R.string.history_retention))
            }

            entries.forEach { entry ->
                SectionCard(
                    title = formatDate(entry.createdAt),
                    subtitle = statusText(entry),
                ) {
                    if (entry.status == EntryStatus.DONE) {
                        if (entry.text.isBlank()) {
                            Hint(stringResource(R.string.history_no_speech))
                        } else {
                            Text(
                                entry.text,
                                style = MaterialTheme.typography.bodyLarge,
                                color = AmberPalette.Text,
                            )
                        }
                    } else if (entry.status == EntryStatus.FAILED) {
                        Hint(entry.error ?: stringResource(R.string.history_failed))
                    } else {
                        Hint(stringResource(if (entry.status == EntryStatus.TRANSCRIBING) R.string.history_transcribing else R.string.history_waiting))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (entry.text.isNotBlank()) {
                            GhostButton(stringResource(R.string.history_copy), onClick = { copy(entry) })
                            GhostButton(
                                stringResource(if (playingId == entry.id) R.string.history_stop else R.string.history_play),
                                onClick = { play(entry) },
                            )
                        }
                        if (entry.status == EntryStatus.PENDING || entry.status == EntryStatus.FAILED) {
                            GhostButton(stringResource(R.string.history_retry), onClick = {
                                scope.launch {
                                    graph.dictationStore.retry(entry.id)
                                    graph.dictationQueue.schedule()
                                }
                            })
                        } else if (entry.status == EntryStatus.DONE) {
                            GhostButton(stringResource(R.string.history_retranscribe), onClick = {
                                stopPlayback()
                                scope.launch {
                                    graph.dictationStore.retry(entry.id)
                                    graph.dictationQueue.schedule()
                                }
                            })
                        }
                        GhostButton(
                            stringResource(R.string.history_delete),
                            onClick = {
                                stopPlayback()
                                scope.launch { graph.dictationStore.delete(entry.id) }
                            },
                            color = AmberPalette.Error,
                        )
                    }
                }
            }

            if (entries.any { it.finished }) {
                DangerAction(stringResource(R.string.history_clear)) { confirmClear = true }
            }
        }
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
                    scope.launch { graph.dictationStore.clearCompleted() }
                }) { Text(stringResource(R.string.clear), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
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
