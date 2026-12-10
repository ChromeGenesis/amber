package app.amethyst.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.amethyst.R
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.text.Snippet
import app.amethyst.ui.ChevronRight
import app.amethyst.ui.GhostButton
import app.amethyst.ui.Hint
import app.amethyst.ui.RowDivider
import app.amethyst.ui.SectionCard
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.AmberShapes

/**
 * Voice shortcuts: speak the trigger phrase alone and the saved text lands in the field
 * exactly as written. Editing happens in one dialog; deleting needs the same two taps
 * as editing learned dictionary entries, by design.
 */
@Composable
fun SnippetsScreen(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf<Int?>(null) }
    val snippets = settings.snippets

    SubPage(modifier) {
        SectionCard(title = stringResource(R.string.settings_snippets)) {
            if (snippets.isEmpty()) {
                Hint(stringResource(R.string.snippets_empty))
            }
            snippets.forEachIndexed { index, snippet ->
                if (index > 0) RowDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(AmberShapes.Inner)
                        .clickable { editing = index }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(snippet.trigger, style = MaterialTheme.typography.bodyLarge, color = AmberPalette.Text)
                        Text(
                            snippet.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberPalette.Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ChevronRight()
                }
            }
            GhostButton(stringResource(R.string.snippets_add), onClick = { editing = -1 })
        }
    }

    val index = editing ?: return
    SnippetDialog(
        initial = snippets.getOrNull(index),
        onDismiss = { editing = null },
        onSave = { saved ->
            onUpdateSettings { current ->
                val next = current.snippets.toMutableList()
                if (index >= 0 && index < next.size) next[index] = saved else next += saved
                current.copy(snippets = next.filter { it.trigger.isNotBlank() && it.text.isNotBlank() })
            }
            editing = null
        },
        onDelete = if (index >= 0) {
            {
                onUpdateSettings { current ->
                    current.copy(snippets = current.snippets.filterIndexed { i, _ -> i != index })
                }
                editing = null
            }
        } else {
            null
        },
    )
}

@Composable
private fun SnippetDialog(
    initial: Snippet?,
    onDismiss: () -> Unit,
    onSave: (Snippet) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var trigger by remember { mutableStateOf(initial?.trigger.orEmpty()) }
    var text by remember { mutableStateOf(initial?.text.orEmpty()) }
    val canSave = trigger.isNotBlank() && text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AmberPalette.Surface,
        shape = AmberShapes.Card,
        title = { Text(stringResource(R.string.settings_snippets), color = AmberPalette.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = trigger,
                    onValueChange = { trigger = it },
                    label = { Text(stringResource(R.string.snippets_trigger)) },
                    singleLine = true,
                    shape = AmberShapes.Inner,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.snippets_text)) },
                    minLines = 3,
                    maxLines = 8,
                    shape = AmberShapes.Inner,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(Snippet(trigger.trim(), text.trim())) },
                enabled = canSave,
            ) { Text(stringResource(R.string.save), color = if (canSave) AmberPalette.Primary else AmberPalette.Muted) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.remove), color = AmberPalette.Error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            }
        },
    )
}
