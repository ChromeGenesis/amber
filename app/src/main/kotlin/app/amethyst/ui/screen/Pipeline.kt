package app.amethyst.ui.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amethyst.R
import app.amethyst.core.engine.Fallback
import app.amethyst.core.engine.ReadyFallback
import app.amethyst.core.engine.ServerProviders
import app.amethyst.core.engine.Servers
import app.amethyst.core.onboarding.CleanupServices
import app.amethyst.core.privacy.TrustLevel
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.settings.CleanupChoice
import app.amethyst.core.settings.EngineConfig
import app.amethyst.core.settings.FallbackMode
import app.amethyst.core.settings.FallbackSettings
import app.amethyst.core.settings.WritingStyle
import app.amethyst.core.text.ChatCleanup
import app.amethyst.core.text.DictionaryEntry
import app.amethyst.core.text.PersonalDictionary
import app.amethyst.ui.AmberIcons
import app.amethyst.ui.ChevronRight
import app.amethyst.ui.ExpandChevron
import app.amethyst.ui.GhostButton
import app.amethyst.ui.GroupLabel
import app.amethyst.ui.GlassSheen
import app.amethyst.ui.Hint
import app.amethyst.ui.NavRow
import app.amethyst.ui.PageGutter
import app.amethyst.ui.LearnMore
import app.amethyst.ui.liquidGlass
import app.amethyst.ui.RadioRow
import app.amethyst.ui.RowDivider
import app.amethyst.ui.SectionCard
import app.amethyst.ui.ToggleRow
import app.amethyst.ui.Unfold
import app.amethyst.ui.engineName
import app.amethyst.ui.foldState
import app.amethyst.ui.recognitionRowName
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.AmberShapes
import app.amethyst.ui.theme.badgeLabel
import app.amethyst.ui.words
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Who rewrites the recognized text, chosen apart from who recognizes it: local Whisper can be
 * cleaned up by a model on Tinfoil, Claude, Gemini, Groq, OpenAI or an own server. One row per
 * service ([CleanupServiceList]), each opening a sheet with its key and its models; the one in
 * use is marked and says its model.
 */
@Composable
fun CleanupScreen(
    settings: AmethystSettings,
    access: CleanupAccess,
    modifier: Modifier = Modifier,
    // For the screenshots: a sheet open.
    initialSheet: ServiceSheet? = null,
    onOpenDictionary: () -> Unit = {},
) {
    val services = rememberServiceRows(settings, access)
    // A cleanup whose server was removed runs nowhere: shown as off, which is what happens.
    val current = settings.cleanup
    val row = CleanupServices.rowOf(services.rows, current)
    val sheet = remember { mutableStateOf(initialSheet) }

    SubPage(modifier) {
        // The choice stands on the page itself: a heading, then the glass tiles - no card
        // around the tiles, so nothing is a card inside a card.
        Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
            Text(stringResource(R.string.cleanup_who), style = MaterialTheme.typography.headlineMedium, color = AmberPalette.Text)
        }
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CleanupServiceList(
                settings, access, services, inUse = current, sheet = sheet,
                write = CleanupServices::forEveryApp,
                offSelected = current == null || row == null,
                onOff = { access.onUpdateSettings { it.copy(cleanup = null) } },
            )
            CleanupLeavesPhoneHint(settings.activeEngine?.trustLevelForDisplay(), row?.engine?.trustLevelForDisplay())
            GroupLabel(stringResource(R.string.cleanup_level))
            RadioRow(
                stringResource(R.string.cleanup_level_light),
                stringResource(R.string.cleanup_level_light_note),
                selected = settings.cleanupLevel == app.amethyst.core.settings.CleanupLevel.LIGHT,
                onSelect = { access.onUpdateSettings { it.copy(cleanupLevel = app.amethyst.core.settings.CleanupLevel.LIGHT) } },
            )
            RadioRow(
                stringResource(R.string.cleanup_level_medium),
                stringResource(R.string.cleanup_level_medium_note),
                selected = settings.cleanupLevel == app.amethyst.core.settings.CleanupLevel.MEDIUM,
                onSelect = { access.onUpdateSettings { it.copy(cleanupLevel = app.amethyst.core.settings.CleanupLevel.MEDIUM) } },
            )
            LearnMore(stringResource(R.string.cleanup_who_more))
        }
        CleanupDictionaryCard(settings, access.onUpdateSettings, onOpenDictionary)
        // The instructions and the prompt live on their own page now, one tap from
        // Home under Your words - not at the bottom of this page.
    }
}

/** Your own instructions and the system prompt they end up in, on one page. */
@Composable
fun PromptsScreen(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    SubPage(modifier) {
        CleanupInstructionCard(settings, onUpdateSettings)
        SystemPromptCard(settings, onUpdateSettings)
        CleanupPromptCard(settings)
    }
}

/** Typing pauses this long before the addition is saved. */
private const val ADDITION_SAVE_MS = 600L

/**
 * The personal dictionary's place on the Cleanup page: the learning switch and one row into
 * the dictionary itself. The words live on their own page ([DictionaryScreen]) - a list that
 * only grows does not belong at the bottom of this one.
 */
@Composable
private fun CleanupDictionaryCard(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
    onOpenDictionary: () -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.dictionary_title),
        learnMore = stringResource(R.string.dictionary_more),
    ) {
        ToggleRow(
            stringResource(R.string.dictionary_learn),
            null,
            checked = settings.learnFromCorrections,
            onChange = { on -> onUpdateSettings { it.copy(learnFromCorrections = on) } },
        )
        NavRow(
            title = stringResource(R.string.dictionary_manage),
            summary = pluralStringResource(R.plurals.dictionary_count, settings.personalDictionary.size, settings.personalDictionary.size),
            onClick = onOpenDictionary,
        )
    }
}

/**
 * The personal dictionary as a dictionary: words A-Z under letter headings that stick while
 * scrolling, a letter rail on the edge to jump to a letter, and search plus add pinned at
 * the top - never behind a scroll. One row per word, a dialog to add or edit it, long-press
 * to select several for deleting.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DictionaryScreen(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf<Int?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedTerms by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val entries = settings.personalDictionary
    val needle = query.trim()
    // Alphabetical, as a dictionary is: a word is found by its first letter, not by the day
    // it was learned. Rows keep their real index for the dialog.
    val sections = remember(entries, needle) {
        entries.withIndex()
            .filter { (_, entry) ->
                needle.isEmpty() || entry.term.contains(needle, ignoreCase = true) ||
                    entry.heard.any { it.contains(needle, ignoreCase = true) }
            }
            .sortedBy { it.value.term.lowercase() }
            .groupBy { sectionLetter(it.value.term) }
            .entries
            .sortedWith(compareBy({ if (it.key == "#") 1 else 0 }, { it.key }))
    }
    val sectionStarts = remember(sections) {
        val starts = mutableMapOf<String, Int>()
        var flatAt = 0
        for ((letter, rows) in sections) {
            starts[letter] = flatAt
            flatAt += 1 + rows.size
        }
        starts
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun toggleTerm(term: String) {
        selectedTerms = if (term in selectedTerms) selectedTerms - term else selectedTerms + term
    }

    Column(modifier.fillMaxSize().padding(horizontal = PageGutter)) {
        if (selecting) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    pluralStringResource(R.plurals.dictionary_selected_count, selectedTerms.size, selectedTerms.size),
                    style = MaterialTheme.typography.bodyLarge,
                    color = AmberPalette.Text,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { confirmDelete = true }, enabled = selectedTerms.isNotEmpty()) {
                    Text(
                        stringResource(R.string.dictionary_delete_selected),
                        color = if (selectedTerms.isNotEmpty()) AmberPalette.Error else AmberPalette.Muted,
                    )
                }
                IconButton(onClick = {
                    selecting = false
                    selectedTerms = emptySet()
                }) {
                    Icon(AmberIcons.Close, contentDescription = stringResource(R.string.cancel), tint = AmberPalette.Muted)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.dictionary_search)) },
                    singleLine = true,
                    shape = AmberShapes.Inner,
                    colors = fieldColors(),
                    modifier = Modifier.weight(1f),
                )
                if (entries.isNotEmpty()) {
                    IconButton(onClick = { selecting = true }) {
                        Icon(AmberIcons.Checklist, contentDescription = stringResource(R.string.dictionary_select), tint = AmberPalette.Primary)
                    }
                }
                if (entries.size < PersonalDictionary.MAX_ENTRIES) {
                    IconButton(onClick = { editing = -1 }) {
                        Icon(AmberIcons.Add, contentDescription = stringResource(R.string.dictionary_add), tint = AmberPalette.Primary)
                    }
                }
            }
        }
        if (entries.size >= PersonalDictionary.MAX_ENTRIES) {
            Hint(stringResource(R.string.dictionary_full, PersonalDictionary.MAX_ENTRIES))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                entries.isEmpty() -> Hint(stringResource(R.string.dictionary_empty), modifier = Modifier.padding(top = 16.dp))
                sections.isEmpty() -> Hint(stringResource(R.string.dictionary_search_none, query.trim()), modifier = Modifier.padding(top = 16.dp))
                else -> {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        sections.forEach { (letter, rows) ->
                            stickyHeader(key = "h-$letter") {
                                Text(
                                    letter,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AmberPalette.Primary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(AmberPalette.Background)
                                        .padding(vertical = 6.dp),
                                )
                            }
                            itemsIndexed(rows, key = { _, indexed -> "e-${indexed.value.term}" }) { rowAt, indexed ->
                                if (rowAt > 0) RowDivider()
                                DictionaryEntryRow(
                                    entry = indexed.value,
                                    selecting = selecting,
                                    checked = indexed.value.term in selectedTerms,
                                    onClick = { if (selecting) toggleTerm(indexed.value.term) else editing = indexed.index },
                                    onLongClick = {
                                        if (!selecting) {
                                            selecting = true
                                            toggleTerm(indexed.value.term)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (sections.size > 1) {
                        Column(
                            Modifier.align(Alignment.CenterEnd).padding(end = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            sections.forEach { (letter, _) ->
                                Text(
                                    letter,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = AmberPalette.Primary,
                                    modifier = Modifier
                                        .clickable {
                                            sectionStarts[letter]?.let { at ->
                                                scope.launch { listState.animateScrollToItem(at) }
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = AmberPalette.Surface,
            shape = AmberShapes.Card,
            title = { Text(stringResource(R.string.dictionary_delete_selected), color = AmberPalette.Text) },
            text = { Hint(stringResource(R.string.dictionary_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    // Snapshot first: the settings transform runs later, on the store's
                    // thread, and must not read the selection after it was cleared here.
                    val toDelete = selectedTerms
                    selectedTerms = emptySet()
                    selecting = false
                    onUpdateSettings { current ->
                        current.copy(
                            personalDictionary = current.personalDictionary.filterNot { it.term in toDelete },
                        )
                    }
                }) { Text(stringResource(R.string.remove), color = AmberPalette.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            },
        )
    }

    val index = editing ?: return
    val entry = entries.getOrNull(index)
    if (index >= 0 && entry == null) {
        editing = null
        return
    }
    DictionaryDialog(
        entry = entry,
        existing = entries,
        editing = index.takeIf { it >= 0 },
        onSave = { saved ->
            // Applied to the list as it stands now, matched by the term being edited:
            // a snapshot taken when the dialog opened would lose entries learned
            // in the meantime, and an index could point at the wrong word entirely.
            val originalTerm = entry?.term
            onUpdateSettings { current ->
                val list = current.personalDictionary.toMutableList()
                val at = if (originalTerm != null) {
                    list.indexOfFirst { it.term.equals(originalTerm, ignoreCase = true) }
                } else {
                    -1
                }
                if (at >= 0) list[at] = saved else list += saved
                current.copy(personalDictionary = PersonalDictionary.sanitized(list))
            }
            editing = null
        },
        onDelete = if (index >= 0) {
            val term = entry?.term
            {
                if (term != null) {
                    onUpdateSettings { current ->
                        current.copy(
                            personalDictionary = current.personalDictionary.filterNot {
                                it.term.equals(term, ignoreCase = true)
                            },
                        )
                    }
                }
                editing = null
            }
        } else {
            null
        },
        onDismiss = { editing = null },
    )
}

/** The section a [term] sorts under: its first letter, folded (Ä under A, ß under S). */
private fun sectionLetter(term: String): String {
    val first = term.trim().firstOrNull() ?: return "#"
    return when (val upper = first.uppercase()) {
        "Ä", "À", "Á", "Â", "Ã", "Å" -> "A"
        "È", "É", "Ê", "Ë" -> "E"
        "Ì", "Í", "Î", "Ï" -> "I"
        "Ò", "Ó", "Ô", "Õ" -> "O"
        "Ù", "Ú", "Û" -> "U"
        "Ç" -> "C"
        "Ñ" -> "N"
        "SS" -> "S"
        else -> upper.takeIf { it.length == 1 && it.first() in 'A'..'Z' } ?: "#"
    }
}

/** One dictionary word: its spelling, what the recognizer writes instead, and the way in. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DictionaryEntryRow(
    entry: DictionaryEntry,
    selecting: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(AmberShapes.Inner)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (selecting) {
            // Visual only: the row handles the tap, so the checkbox never toggles twice.
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = AmberPalette.Primary,
                    uncheckedColor = AmberPalette.Muted,
                    checkmarkColor = AmberPalette.Background,
                ),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.term, style = MaterialTheme.typography.bodyLarge, color = AmberPalette.Text)
            val heard = entry.heard.filter { it.isNotBlank() }
            if (heard.isNotEmpty()) {
                Hint(
                    stringResource(
                        if (entry.correct) R.string.dictionary_fixes else R.string.dictionary_hears,
                        heard.joinToString(", "),
                    ),
                )
            }
        }
        if (!selecting) ChevronRight()
    }
}

/** One word: its spelling, the forms the recognizer writes instead, and whether they always replace. */
@Composable
private fun DictionaryDialog(
    entry: DictionaryEntry?,
    existing: List<DictionaryEntry>,
    editing: Int?,
    onSave: (DictionaryEntry) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var term by remember(entry) { mutableStateOf(entry?.term.orEmpty()) }
    var heardText by remember(entry) { mutableStateOf(entry?.heard.orEmpty().joinToString(", ")) }
    var correct by remember(entry) { mutableStateOf(entry?.correct == true) }
    val heard = remember(heardText) {
        heardText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
    val duplicate = PersonalDictionary.taken(existing, term, editing)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AmberPalette.Surface,
        shape = AmberShapes.Card,
        title = { Text(stringResource(if (entry == null) R.string.dictionary_add else R.string.dictionary_edit), color = AmberPalette.Text) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = term,
                    onValueChange = { term = it.take(PersonalDictionary.MAX_CHARS) },
                    label = { Text(stringResource(R.string.dictionary_term)) },
                    placeholder = { Text(stringResource(R.string.dictionary_term_placeholder)) },
                    supportingText = { Text(stringResource(R.string.char_count, term.length, PersonalDictionary.MAX_CHARS)) },
                    singleLine = true,
                    shape = AmberShapes.Inner,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = heardText,
                    onValueChange = { heardText = it.take(PersonalDictionary.MAX_CHARS * 8) },
                    label = { Text(stringResource(R.string.dictionary_heard)) },
                    placeholder = { Text(stringResource(R.string.dictionary_heard_placeholder)) },
                    supportingText = { Text(stringResource(R.string.dictionary_heard_note)) },
                    minLines = 1,
                    maxLines = 3,
                    shape = AmberShapes.Inner,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (heard.isNotEmpty()) {
                    ToggleRow(
                        stringResource(R.string.dictionary_correct),
                        stringResource(R.string.dictionary_correct_note),
                        checked = correct,
                        onChange = { correct = it },
                    )
                }
                if (duplicate) Hint(stringResource(R.string.dictionary_duplicate), AmberPalette.Error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = term.isNotBlank() && !duplicate,
                onClick = { onSave(DictionaryEntry(term.trim(), heard, correct && heard.isNotEmpty())) },
            ) {
                Text(stringResource(R.string.save), color = AmberPalette.Primary)
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = AmberPalette.Error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = AmberPalette.Muted) }
            }
        },
    )
}

/**
 * The system prompt itself, editable: the field starts with the prompt as sent (the built-in
 * one, with the dictionary in it), and typing saves the text as the user's own prompt in
 * place of the built-in rules. Clearing it or resetting brings the built-in prompt back.
 */
@Composable
private fun SystemPromptCard(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
) {
    val builtIn = remember(settings.cleanupInstruction, settings.personalDictionary) {
        ChatCleanup.systemPrompt(
            WritingStyle.AS_SPOKEN,
            null,
            settings.cleanupInstruction,
            dictionary = settings.personalDictionary,
        )
    }
    var text by remember(settings.systemPromptOverride) {
        mutableStateOf(settings.systemPromptOverride ?: builtIn)
    }
    // Untouched, the field follows the built-in prompt (a learned dictionary word changes
    // it); once the user edits, the field is theirs and stays.
    LaunchedEffect(builtIn) {
        if (settings.systemPromptOverride == null) text = builtIn
    }

    fun persist() {
        val value = text.trim()
        val stored = when {
            value.isEmpty() -> null
            value == builtIn.trim() -> null
            else -> value.take(ChatCleanup.MAX_SYSTEM_PROMPT_CHARS)
        }
        if (stored != settings.systemPromptOverride) onUpdateSettings { it.copy(systemPromptOverride = stored) }
    }

    SectionCard(title = stringResource(R.string.prompts_system_title)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(ChatCleanup.MAX_SYSTEM_PROMPT_CHARS) },
            label = { Text(stringResource(R.string.prompts_system_title)) },
            supportingText = { Text(stringResource(R.string.char_count, text.length, ChatCleanup.MAX_SYSTEM_PROMPT_CHARS)) },
            minLines = 8,
            maxLines = 16,
            shape = AmberShapes.Inner,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Hint(stringResource(R.string.prompts_system_note))
        if (settings.systemPromptOverride != null) {
            GhostButton(stringResource(R.string.prompts_system_reset), onClick = { text = builtIn })
        }
    }

    // Saved a moment after typing stops, and when the page goes, as the addition is.
    LaunchedEffect(text) {
        delay(ADDITION_SAVE_MS)
        persist()
    }
    val latestPersist by rememberUpdatedState(::persist)
    DisposableEffect(Unit) {
        onDispose { latestPersist() }
    }
}

/** The assembled prompt, read-only: the fixed rules, the dictionary, the instructions, the style. */
@Composable
private fun CleanupPromptCard(settings: AmethystSettings) {
    var show by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        title = stringResource(R.string.cleanup_prompt_title),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AmberShapes.Inner)
                .clickable { show = !show }
                .foldState(show)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.cleanup_view_prompt), style = MaterialTheme.typography.bodyLarge, color = AmberPalette.Text, modifier = Modifier.weight(1f))
            ExpandChevron(show)
        }
        Unfold(show) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // As sent for an app with the default style; the app's own style and
                // instruction take their places in it, and the language is named when known.
                val prompt = remember(settings.cleanupInstruction, settings.personalDictionary, settings.systemPromptOverride) {
                    ChatCleanup.systemPrompt(
                        WritingStyle.AS_SPOKEN,
                        null,
                        settings.cleanupInstruction,
                        dictionary = settings.personalDictionary,
                        systemPromptOverride = settings.systemPromptOverride,
                    )
                }
                Text(
                    prompt,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
                    color = AmberPalette.Text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AmberShapes.Inner)
                        .background(AmberPalette.Elevated)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                Hint(stringResource(R.string.cleanup_prompt_note, ChatCleanup.EXAMPLES.size))
            }
        }
    }
}

/**
 * The user's own instructions for every app; the prompt they end up in is shown below.
 * The fixed rules come first and win over the instructions.
 */
@Composable
private fun CleanupInstructionCard(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
) {
    var addition by remember { mutableStateOf(settings.cleanupInstruction.orEmpty()) }

    fun persist() {
        val typed = addition.trim().ifEmpty { null }
        if (typed != settings.cleanupInstruction) onUpdateSettings { it.copy(cleanupInstruction = typed) }
    }

    SectionCard(
        title = stringResource(R.string.cleanup_addition),
        learnMore = stringResource(R.string.cleanup_addition_more),
    ) {
        OutlinedTextField(
            value = addition,
            onValueChange = { addition = it.take(ChatCleanup.INSTRUCTION_CHARS) },
            label = { Text(stringResource(R.string.cleanup_addition_label)) },
            placeholder = { Text(stringResource(R.string.cleanup_addition_placeholder)) },
            supportingText = { Text(stringResource(R.string.char_count, addition.length, ChatCleanup.INSTRUCTION_CHARS)) },
            minLines = 4,
            maxLines = 10,
            shape = AmberShapes.Inner,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    // Saved a moment after typing stops, and when the page goes, as an app's instruction is.
    LaunchedEffect(addition) {
        delay(ADDITION_SAVE_MS)
        persist()
    }
    val latestPersist by rememberUpdatedState(::persist)
    DisposableEffect(Unit) {
        onDispose { latestPersist() }
    }
}

/** Said wherever the cleanup is chosen: a server cleanup after local recognition sends the text out. */
@Composable
internal fun CleanupLeavesPhoneHint(recognition: TrustLevel?, cleanup: TrustLevel?) {
    if (recognition != null && cleanup != null && cleanup.strictness > recognition.strictness) {
        Hint(stringResource(R.string.cleanup_leaves_phone), AmberPalette.Primary)
    }
}

/**
 * Who takes a recording the engine's server could not: the best model on the phone, nobody,
 * or an engine the user picks - only ever one at least as private as the recognition.
 */
@Composable
fun FallbackScreen(
    settings: AmethystSettings,
    onUpdateSettings: ((AmethystSettings) -> AmethystSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = settings.activeEngine
    val fallback = settings.fallback
    // Who steps in changes; whether it prepares stays the user's.
    fun choose(choice: FallbackSettings) = onUpdateSettings { it.copy(fallback = choice.copy(prepare = it.fallback.prepare)) }

    SubPage(modifier) {
        SectionCard(
            title = stringResource(R.string.fallback_who),
            subtitle = stringResource(R.string.fallback_who_subtitle),
            learnMore = stringResource(R.string.fallback_who_more),
        ) {
            if (primary != null && primary.runsOnPhone()) {
                Hint(stringResource(R.string.fallback_runs_on_phone, engineName(primary)), AmberPalette.Primary)
            }
            RadioRow(
                stringResource(R.string.fallback_automatic), stringResource(R.string.fallback_automatic_note),
                selected = fallback.mode == FallbackMode.AUTOMATIC,
                onSelect = { choose(FallbackSettings(FallbackMode.AUTOMATIC)) },
            )
            RadioRow(
                stringResource(R.string.off), stringResource(R.string.fallback_off_note),
                selected = fallback.mode == FallbackMode.OFF,
                onSelect = { choose(FallbackSettings(FallbackMode.OFF)) },
            )
            val choices = primary?.let { Fallback.choices(Servers.recognizers(settings), it) { engine -> engine.trustLevelForDisplay() } }.orEmpty()
            choices.forEach { engine ->
                RadioRow(
                    recognitionRowName(engine),
                    engine.trustLevelForDisplay().badgeLabel(),
                    selected = fallback.mode == FallbackMode.ENGINE && fallback.engineId == engine.id,
                    onSelect = { choose(FallbackSettings(FallbackMode.ENGINE, engine.id)) },
                )
            }
            val chosen = fallback.engineId?.let { id -> settings.engines.firstOrNull { it.id == id } }
            if (fallback.mode == FallbackMode.ENGINE && primary != null && chosen != null && chosen !in choices) {
                Hint(stringResource(R.string.fallback_less_private, engineName(chosen), engineName(primary)), AmberPalette.Primary)
            }
        }
        if (ReadyFallback.preparable(fallback, settings.engines) && (primary == null || !primary.runsOnPhone())) {
            SectionCard(
                title = stringResource(R.string.fallback_ready),
                subtitle = stringResource(R.string.fallback_ready_subtitle),
                learnMore = stringResource(R.string.fallback_ready_more),
            ) {
                ToggleRow(
                    stringResource(R.string.fallback_prepare),
                    stringResource(R.string.fallback_prepare_note),
                    checked = fallback.prepare,
                    onChange = { on -> onUpdateSettings { it.copy(fallback = it.fallback.copy(prepare = on)) } },
                )
                if (fallback.prepare) Hint(stringResource(R.string.fallback_prepare_on))
            }
        }
    }
}

/** The engine whose chat model does [choice] - by default the cleanup for every app - if any. */
internal fun AmethystSettings.cleanupEngine(choice: CleanupChoice? = cleanup): EngineConfig? =
    choice?.let { engines.firstOrNull { engine -> engine.id == it.engineId } }

/** A cleanup in a few words - "DeepSeek V4.1 Flash · Tinfoil (Enclave)" - or null when off. */
@Composable
internal fun AmethystSettings.cleanupSummary(choice: CleanupChoice? = cleanup): String? {
    if (choice == null) return null
    val engine = cleanupEngine(choice) ?: return null
    val model = ServerProviders.forEngine(engine, this).cleanupModel(choice.model)?.label ?: choice.model
    return "$model · ${engineName(engine)}"
}

/** A recording that never leaves the phone has no server that could fail. */
private fun EngineConfig.runsOnPhone(): Boolean = trustLevelForDisplay() == TrustLevel.ON_DEVICE
