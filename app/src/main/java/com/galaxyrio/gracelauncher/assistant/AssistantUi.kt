package com.galaxyrio.gracelauncher.assistant

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.assistant.memory.*
import com.galaxyrio.gracelauncher.magic.isSingleNewlineInsertion
import com.galaxyrio.gracelauncher.ui.components.SelectionHighlight
import com.galaxyrio.gracelauncher.ui.components.selectionHighlightColor
import kotlinx.coroutines.launch
import java.net.URI

@Composable
internal fun AssistantLifecycle(assistant: AssistantController) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(assistant, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) assistant.pause() else if (event == Lifecycle.Event.ON_RESUME) assistant.refreshHealth() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
fun AssistantHome(assistant: AssistantController, modifier: Modifier = Modifier) {
    if (!assistant.enabled || !assistant.homeButtonVisible) return
    FilledIconButton(
        onClick = { assistant.openChat() }, shape = CircleShape,
        modifier = modifier.size(56.dp).testTag("assistant_chat_button"),
    ) {
        Icon(painterResource(R.drawable.ic_assistant_chat), stringResource(R.string.assistant_open_chat), Modifier.size(26.dp))
    }
}

@Composable
internal fun AssistantChat(
    assistant: AssistantController,
    attachmentUiState: AttachmentComposerUiState = AttachmentComposerUiState(),
    onAttachmentPickerRequested: ((AttachmentPickerRequestId) -> Unit)? = null,
    onAttachmentPickerResult: ((AttachmentPickerRequestId, Uri?) -> Unit)? = null,
    onAttachmentRemove: () -> Unit = {},
    onAttachmentPageRangeChanged: (String, String) -> Unit = { _, _ -> },
) {
    if (!assistant.chat.visible) return
    AssistantChatWindow(assistant.chat, assistant.busy, assistant.canCancel, assistant.status,
        showSend = assistant.sendButtonVisible, onSend = assistant::submit, onStop = assistant::cancel, onClose = assistant::closeChat,
        onFocus = assistant::composerFocusChanged, healthAvailable = assistant.healthAvailable, memoryActions = assistant.memoryActions,
        onShared = assistant::submitShared, notesAvailable = assistant.notesAvailable,
        onNotesEdit = assistant::editNotesProposal, onNotesAdd = assistant::addNotesProposal,
        onNotesDismiss = assistant::dismissNotesProposal, onNotesOpen = assistant::openNotes,
        attachmentUiState = attachmentUiState,
        onAttachmentPickerRequested = onAttachmentPickerRequested,
        onAttachmentPickerResult = onAttachmentPickerResult,
        onAttachmentRemove = onAttachmentRemove,
        onAttachmentPageRangeChanged = onAttachmentPageRangeChanged)
}

private fun memoryChipLabel(chip: MemoryChip) = when (chip) {
    MemoryChip.SAVE -> R.string.memory_chip_save
    MemoryChip.RECALL -> R.string.memory_chip_recall
    MemoryChip.DELETE -> R.string.memory_chip_delete
    MemoryChip.PURGE -> R.string.memory_chip_purge
}

private fun SlashCommand.chip(): MemoryChip? = when (this) {
    SlashCommand.REMEMBER -> MemoryChip.SAVE
    SlashCommand.RECALL -> MemoryChip.RECALL
    SlashCommand.FORGET -> MemoryChip.DELETE
    SlashCommand.PURGE -> MemoryChip.PURGE
    else -> null
}

private fun SlashCommand.source(): ChatSource? = when (this) {
    SlashCommand.WEB -> ChatSource.WEB
    SlashCommand.PHOTOS -> ChatSource.PHOTOS
    SlashCommand.NEWS -> ChatSource.NEWS
    SlashCommand.WIKIPEDIA -> ChatSource.WIKIPEDIA
    SlashCommand.HEALTH -> ChatSource.HEALTH
    SlashCommand.NOTES -> ChatSource.NOTES
    else -> null
}

private fun SlashCommand.changesSourceOrMemory() = source() != null || chip() != null || regionalSource != null

internal fun assistantSlashSuggestions(
    chat: AssistantChatState,
    input: String,
    healthAvailable: Boolean,
    notesAvailable: Boolean,
): List<SlashCommand> {
    val rows = slashSuggestions(input, healthAvailable, notesAvailable)
    if (!chat.attachmentLocalOnly && !chat.attachmentSubmissionBlocked) return rows
    return rows.filterNot { it != SlashCommand.CLEAR && it.changesSourceOrMemory() }
}

private fun SlashCommand.description() = when (this) {
    SlashCommand.WEB -> R.string.slash_web
    SlashCommand.PHOTOS -> R.string.slash_photos
    SlashCommand.NEWS -> R.string.slash_news
    SlashCommand.WORLD_NEWS -> R.string.slash_world_news
    SlashCommand.USA_NEWS -> R.string.slash_usa_news
    SlashCommand.EU_NEWS -> R.string.slash_eu_news
    SlashCommand.INDIA_NEWS -> R.string.slash_india_news
    SlashCommand.WIKIPEDIA -> R.string.slash_wikipedia
    SlashCommand.HEALTH -> R.string.slash_health
    SlashCommand.NOTES -> R.string.slash_notes
    SlashCommand.NOTE -> R.string.slash_note
    SlashCommand.TODO -> R.string.slash_todo
    SlashCommand.REMEMBER -> R.string.slash_remember
    SlashCommand.RECALL -> R.string.slash_recall
    SlashCommand.FORGET -> R.string.slash_forget
    SlashCommand.PURGE -> R.string.slash_purge
    SlashCommand.HISTORY -> R.string.slash_history
    SlashCommand.CLEAR -> R.string.slash_clear
}

/**
 * A source/memory row becomes the same chip the + menu sets (one-shot memory chips replace each other); /history just types its prefix.
 * A regional News row instead submits its bare command through [onSend] (the controller's one guarded path); never while [busy].
 */
internal fun applySlash(chat: AssistantChatState, command: SlashCommand, busy: Boolean, onSend: () -> Unit) {
    if (command != SlashCommand.CLEAR && (chat.attachmentSubmissionBlocked ||
            chat.attachmentLocalOnly && command.changesSourceOrMemory())) return
    if (command.regionalSource != null) {
        if (!busy) { chat.draft = "/${command.token}"; onSend() }
        return
    }
    val source = command.source()
    val chip = command.chip()
    when {
        source != null -> { chat.source = source; chat.draft = "" }
        chip != null -> { chat.memoryChip = chip; chat.draft = "" }
        else -> chat.draft = "/${command.token} "
    }
}

internal fun canSubmitAssistantInput(draft: String, busy: Boolean, recall: Boolean) =
    (!busy || isClearCommand(draft)) && (draft.isNotBlank() || recall)

internal fun shouldSubmitAttachmentClearBeforeSlashCompletion(chat: AssistantChatState) =
    (chat.attachmentLocalOnly || chat.attachmentSubmissionBlocked) && isClearCommand(chat.draft)

internal fun shouldShowAssistantResponse(turn: ChatTurn) = turn.response.isNotBlank() || !turn.complete

internal fun regionNewsLabel(source: ChatSource) = when (source) {
    ChatSource.NEWS_WORLD -> R.string.assistant_news_world
    ChatSource.NEWS_USA -> R.string.assistant_news_usa
    ChatSource.NEWS_EU -> R.string.assistant_news_eu
    else -> R.string.assistant_news_india
}

private fun sourceLabel(source: ChatSource) = when (source) {
    ChatSource.NEWS_WORLD, ChatSource.NEWS_USA, ChatSource.NEWS_EU, ChatSource.NEWS_INDIA -> regionNewsLabel(source)
    ChatSource.WIKIPEDIA -> R.string.assistant_wikipedia
    ChatSource.PHOTOS -> R.string.assistant_photos
    ChatSource.HEALTH -> R.string.assistant_health
    ChatSource.NOTES -> R.string.assistant_notes
    ChatSource.NEWS -> R.string.assistant_news
    else -> R.string.assistant_web_search
}

// 5 rows: 48.dp min row height, 4.dp spacing, 4.dp vertical padding each side.
private val SlashListMaxHeight = (5 * 48 + 4 * 4 + 8).dp

/** Slash-row style highlight for the keyboard-focused, hovered or pressed menu row. */
@Composable
private fun Modifier.highlightWhenActive(interaction: MutableInteractionSource): Modifier {
    val active = interaction.collectIsFocusedAsState().value || interaction.collectIsHoveredAsState().value ||
        interaction.collectIsPressedAsState().value
    return background(if (active) selectionHighlightColor() else Color.Transparent, SelectionHighlight.Shape)
}

@Composable
internal fun AssistantChatWindow(
    chat: AssistantChatState, busy: Boolean, canCancel: Boolean, status: String,
    showSend: Boolean = true, onSend: () -> Unit, onStop: () -> Unit, onClose: () -> Unit, onFocus: (Boolean) -> Unit = {}, healthAvailable: Boolean = false,
    memoryActions: MemoryActions = MemoryActions.None, onShared: (SharedAction) -> Unit = {},
    notesAvailable: Boolean = false,
    onNotesEdit: (Long, Long, String, Boolean) -> Unit = { _, _, _, _ -> },
    onNotesAdd: (Long, Long) -> Unit = { _, _ -> }, onNotesDismiss: (Long, Long) -> Unit = { _, _ -> }, onNotesOpen: () -> Unit = {},
    attachmentUiState: AttachmentComposerUiState = AttachmentComposerUiState(),
    onAttachmentPickerRequested: ((AttachmentPickerRequestId) -> Unit)? = null,
    onAttachmentPickerResult: ((AttachmentPickerRequestId, Uri?) -> Unit)? = null,
    onAttachmentRemove: () -> Unit = {},
    onAttachmentPageRangeChanged: (String, String) -> Unit = { _, _ -> },
) {
    BackHandler(onBack = onClose)
    val busy = busy || chat.photos.busy
    val canCancel = canCancel || chat.photos.busy
    val removePhotosDescription = stringResource(R.string.photos_remove)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val scroll = rememberLazyListState()
    var activePickerRequest by rememberSaveable { mutableStateOf<String?>(null) }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requestId = activePickerRequest?.let(::AttachmentPickerRequestId)
        if (requestId != null) {
            activePickerRequest = null
            onAttachmentPickerResult?.invoke(requestId, uri)
        }
    }
    val canPickAttachment = attachmentUiState.canPick && !attachmentUiState.isProcessing &&
        activePickerRequest == null && onAttachmentPickerRequested != null && onAttachmentPickerResult != null
    LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
    DisposableEffect(Unit) { onDispose { onFocus(false) } }
    LaunchedEffect(chat.turns.size, chat.turns.lastOrNull()?.response) {
        if (chat.turns.isNotEmpty() && !scroll.isScrollInProgress) scroll.scrollToItem(chat.turns.lastIndex)
    }
    val canSubmitWhileAttachmentBlocked = !chat.attachmentSubmissionBlocked || isClearCommand(chat.draft)
    val canSubmit = canSubmitWhileAttachmentBlocked && if (isPdfSummaryRequest(chat, chat.draft)) {
        canSubmitPdfSummary(attachmentUiState, chat.attachmentSubmissionBlocked, busy)
    } else canSubmitAssistantInput(chat.draft, busy, chat.memoryChip == MemoryChip.RECALL)
    val send = {
        if (canSubmit) onSend()
    }
    val messageDescription = stringResource(R.string.assistant_message)
    val removeWebDescription = stringResource(R.string.assistant_remove_web_search)
    val removeNewsDescription = stringResource(R.string.assistant_remove_news)
    val removeRegionDescription = stringResource(R.string.assistant_remove_news_region, stringResource(sourceLabel(chat.source)))
    val removeWikipediaDescription = stringResource(R.string.assistant_remove_wikipedia)
    val removeHealthDescription = stringResource(R.string.assistant_remove_health)
    val removeNotesDescription = stringResource(R.string.assistant_remove_notes)
    val toolsDescription = stringResource(R.string.assistant_tools)
    val uriHandler = LocalUriHandler.current
    // Ctrl+O / Ctrl+I; true = handled (down incl. repeats, and up, are consumed so nothing else sees the key).
    val handleShortcut: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { event ->
        val shortcut = chatShortcut(event.nativeKeyEvent.keyCode, event.isCtrlPressed, event.isAltPressed, event.isMetaPressed)
        if (shortcut != null && event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            val closing = chat.toolsMenuOpen
            chat.applyShortcut(shortcut)
            if (closing && !chat.toolsMenuOpen) focus.requestFocus()
        }
        shortcut != null
    }
    val slashListState = rememberLazyListState()
    // Both reset on any text edit, so Escape hides the popup only until the next keystroke.
    var slashDismissed by remember(chat.draft) { mutableStateOf(false) }
    var slashIndex by remember(chat.draft) { mutableIntStateOf(0) }
    val slashRows = if (slashDismissed) emptyList() else assistantSlashSuggestions(chat, chat.draft, healthAvailable, notesAvailable)
    val slashSelected = slashIndex.coerceIn(0, (slashRows.size - 1).coerceAtLeast(0))
    val slashDescription = stringResource(R.string.slash_popup)
    LaunchedEffect(chat.draft, slashDismissed) { slashListState.scrollToItem(0) } // new filter: back to the top
    LaunchedEffect(slashSelected, slashRows.size) {
        val info = slashListState.layoutInfo
        val fully = info.visibleItemsInfo.filter { it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset }
        if (slashRows.isNotEmpty() && fully.none { it.index == slashSelected }) {
            // Rows are uniform (min 48.dp, one-line description), so the selected row goes last or first of the 5 visible.
            if (fully.isNotEmpty() && slashSelected > fully.last().index) slashListState.scrollToItem((slashSelected - 4).coerceAtLeast(0))
            else slashListState.scrollToItem(slashSelected)
        }
    }
    // Exact attachment clear uses the normal submit path; other Enter paths still apply the highlighted slash row first.
    val enter = {
        if (shouldSubmitAttachmentClearBeforeSlashCompletion(chat)) send()
        else if (slashRows.isNotEmpty()) applySlash(chat, slashRows[slashSelected], busy, onSend)
        else send()
    }
    SideEffect { chat.onEnter = enter }
    DisposableEffect(chat) { onDispose { chat.onEnter = null } }
    Surface(Modifier.fillMaxSize().keepScreenOnWhile(chat.visible).testTag("assistant_chat_window")) {
        // Top here; horizontal on each content block; Bottom + IME only on the edge-to-edge composer strip (safeDrawing includes the IME), so the IME is applied once.
        val sideInsets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            if (chat.contextDropped) Text(stringResource(R.string.assistant_context_rolled), sideInsets.padding(16.dp).testTag("assistant_context_notice"), style = MaterialTheme.typography.bodySmall)
            LazyColumn(sideInsets.weight(1f).fillMaxWidth().testTag("assistant_messages"), state = scroll,
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(chat.turns, key = { it.id }) { turn ->
                    Column(Modifier.fillMaxWidth()) {
                        if (turn.request.isNotEmpty()) { // suggested-memory cards have no user bubble
                            Surface(Modifier.align(Alignment.End).widthIn(max = 560.dp),
                                shape = RoundedCornerShape(24.dp, 24.dp, 6.dp, 24.dp),
                                color = MaterialTheme.colorScheme.primaryContainer) {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    Text(turn.request, Modifier.testTag("assistant_request:${turn.id}"))
                                    turn.shared?.let { shared ->
                                        Text(shared.quote, Modifier.padding(top = 8.dp).testTag("assistant_shared_quote:${turn.id}"),
                                            maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                        if (shared.truncated) Text(stringResource(R.string.ask_grace_truncated, shared.usedChars),
                                            Modifier.testTag("assistant_shared_truncated:${turn.id}"), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Surface(Modifier.align(Alignment.Start).widthIn(max = 640.dp),
                            shape = RoundedCornerShape(24.dp, 24.dp, 24.dp, 6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                if (turn.action) Text(stringResource(R.string.assistant_action_result), style = MaterialTheme.typography.labelSmall)
                                if (turn.webSearch) Text(stringResource(R.string.assistant_web_search), style = MaterialTheme.typography.labelSmall)
                                if (turn.source == ChatSource.WIKIPEDIA) Text(stringResource(R.string.assistant_wikipedia), style = MaterialTheme.typography.labelSmall)
                                if (turn.source == ChatSource.HEALTH) Text(stringResource(R.string.assistant_health), style = MaterialTheme.typography.labelSmall)
                                if (turn.source.isNews) Text(stringResource(sourceLabel(turn.source)), style = MaterialTheme.typography.labelSmall)
                                if (turn.searchWarning.isNotBlank()) Text(turn.searchWarning,
                                    Modifier.testTag("assistant_search_warning:${turn.id}"), color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall)
                                if (shouldShowAssistantResponse(turn)) Text(turn.response.ifBlank { stringResource(R.string.assistant_processing) },
                                    Modifier.testTag("assistant_response:${turn.id}"))
                                turn.healthCard?.let { HealthStatusCard(turn.id, it) }
                                turn.newsStatus?.let { NewsStatusLine(turn.id, it) }
                                turn.memoryCard?.let { MemoryCardView(turn.id, it, memoryActions) }
                                turn.notesData?.takeIf { it.successful }?.let { data ->
                                    OutlinedCard(onClick = onNotesOpen, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("assistant_notes_card:${turn.id}")) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(stringResource(R.string.notes_from), style = MaterialTheme.typography.titleSmall)
                                            if (data.tasksRead) Text(stringResource(R.string.notes_counts, data.open, data.done), style = MaterialTheme.typography.bodySmall)
                                            data.listed?.let { Text(stringResource(R.string.notes_listed, it), style = MaterialTheme.typography.bodySmall) }
                                            data.titles.forEach { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                }
                                turn.notesProposals.forEach { p -> NotesProposalCard(turn.id, p, onNotesEdit, onNotesAdd, onNotesDismiss) }
                                if (turn.richSources && turn.complete && turn.inContext && turn.response.isNotBlank() &&
                                    turn.searchWarning.isBlank() && turn.sources.isNotEmpty()) {
                                    Text(pluralStringResource(R.plurals.assistant_web_results_disclosure, turn.sources.size, turn.sources.size),
                                        Modifier.padding(top = 8.dp).testTag("assistant_web_results_disclosure:${turn.id}"),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                turn.sources.forEachIndexed { index, source ->
                                    if (turn.richSources) WebSourceCard(turn.id, index, turn.number(index), source, uriHandler)
                                    else TextButton(onClick = { if (WebSource.safeUrl(source.url)) runCatching { uriHandler.openUri(source.url) } },
                                        modifier = Modifier.testTag("assistant_source:${turn.id}:$index")) {
                                        Text("[${turn.number(index)}] ${source.title} — ${URI(source.url).host}" +
                                            (if (source.provider == ChatSource.WIKIPEDIA) " — " + stringResource(R.string.assistant_wikipedia_contributors) else "") +
                                            (formatPublishedDate(source.publishedDate)?.let { " — $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (turn.showWikipediaSummaryAttribution) {
                                    Text(stringResource(R.string.assistant_wikipedia_adapted), style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.testTag("assistant_wikipedia_attribution:${turn.id}"))
                                }
                                if (turn.source == ChatSource.WIKIPEDIA && turn.sources.isNotEmpty()) {
                                    TextButton(onClick = { runCatching { uriHandler.openUri(WikipediaSearch.LICENSE_URL) } },
                                        modifier = Modifier.testTag("assistant_wikipedia_license:${turn.id}")) { Text("CC BY-SA 4.0") }
                                }
                            }
                        }
                    }
                }
            }
            if (status.isNotBlank() && status != chat.turns.lastOrNull()?.takeIf { it.complete }?.response)
                Text(status, sideInsets.padding(horizontal = 16.dp).testTag("assistant_status"), style = MaterialTheme.typography.bodySmall)
            if (chat.source == ChatSource.PHOTOS) PhotoResults(chat.photos)
            // Shared block, chips and slash popup stay directly above the strip.
            Column(sideInsets.fillMaxWidth().padding(horizontal = 16.dp)) {
                chat.sharedBlock?.let { block -> SharedBlockView(block, chat.source != ChatSource.NONE, busy,
                    chat.attachmentSubmissionBlocked || chat.attachmentLocalOnly, onShared) { chat.sharedBlock = null } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chat.memoryChip?.let { chip ->
                        val label = stringResource(memoryChipLabel(chip))
                        val remove = stringResource(R.string.memory_chip_remove, label)
                        InputChip(selected = true, onClick = { chat.memoryChip = null }, label = { Text(label) }, trailingIcon = { Text("×") },
                            modifier = Modifier.testTag("assistant_memory_chip").semantics { contentDescription = remove })
                    }
                    if (chat.source != ChatSource.NONE) InputChip(selected = true,
                        onClick = { chat.source = ChatSource.NONE },
                        label = { Text(stringResource(sourceLabel(chat.source))) }, trailingIcon = { Text("×") },
                        modifier = Modifier.testTag(when (chat.source) { ChatSource.PHOTOS -> "assistant_photos_chip"; ChatSource.WIKIPEDIA -> "assistant_wikipedia_chip"; ChatSource.HEALTH -> "assistant_health_chip"; ChatSource.NOTES -> "assistant_notes_chip"; ChatSource.NEWS, ChatSource.NEWS_WORLD, ChatSource.NEWS_USA, ChatSource.NEWS_EU, ChatSource.NEWS_INDIA -> "assistant_news_chip"; else -> "assistant_web_chip" })
                            .semantics { contentDescription = when (chat.source) { ChatSource.PHOTOS -> removePhotosDescription; ChatSource.WIKIPEDIA -> removeWikipediaDescription; ChatSource.HEALTH -> removeHealthDescription; ChatSource.NOTES -> removeNotesDescription; ChatSource.NEWS -> removeNewsDescription
                            ChatSource.NEWS_WORLD, ChatSource.NEWS_USA, ChatSource.NEWS_EU, ChatSource.NEWS_INDIA -> removeRegionDescription
                            else -> removeWebDescription } })
                }
                if (slashRows.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = SlashListMaxHeight).padding(vertical = 4.dp)
                    .testTag("assistant_slash_popup").semantics { contentDescription = slashDescription },
                    state = slashListState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(slashRows) { index, command ->
                        val description = stringResource(command.description())
                        Surface(shape = SelectionHighlight.Shape, modifier = Modifier.fillMaxWidth().semantics { selected = index == slashSelected },
                            color = if (index == slashSelected) selectionHighlightColor() else MaterialTheme.colorScheme.surfaceContainer) {
                            TextButton(onClick = { applySlash(chat, command, busy, onSend) },
                                enabled = !chat.attachmentSubmissionBlocked || command == SlashCommand.CLEAR,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).focusProperties { canFocus = false }
                                    .testTag("assistant_slash_row_${command.token}")
                                    .semantics { contentDescription = "/${command.token}, $description" }) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("/${command.token}", style = MaterialTheme.typography.titleSmall)
                                    Text(description, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                attachmentUiState.staged?.let { preview ->
                    AttachmentPreview(preview, onAttachmentRemove)
                }
                if (attachmentUiState.isProcessing) {
                    Row(Modifier.fillMaxWidth().testTag("assistant_attachment_progress"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.assistant_attachment_processing), style = MaterialTheme.typography.bodySmall)
                    }
                }
                attachmentUiState.notice?.let { notice ->
                    Text(stringResource(attachmentNoticeText(notice)), Modifier.fillMaxWidth().testTag("assistant_attachment_notice"),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (!attachmentUiState.pdfControlsCollapsed) attachmentUiState.pageRange?.let { range ->
                    AttachmentPageRangeFields(range, enabled = !busy && !attachmentUiState.isProcessing,
                        onChanged = onAttachmentPageRangeChanged)
                }
                TextField(
                    value = chat.input,
                    onValueChange = { if (slashRows.isNotEmpty() && isSingleNewlineInsertion(chat.input.text, it.text)) enter() else chat.input = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocus(it.isFocused) }
                        .semantics { contentDescription = messageDescription }
                        // The soft keyboard would otherwise consume the first Back (hide only) before BackHandler sees it.
                        .onInterceptKeyBeforeSoftKeyboard { event ->
                            if (event.key != Key.Back) false
                            else { if (event.type == KeyEventType.KeyUp) onClose(); true }
                        }
                        .testTag("assistant_chat_input").onPreviewKeyEvent { event ->
                            if (handleShortcut(event)) return@onPreviewKeyEvent true
                            val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            val popupKey = slashRows.isNotEmpty() && (event.key == Key.DirectionUp || event.key == Key.DirectionDown ||
                                event.key == Key.Tab || event.key == Key.Escape || (isEnter && !event.isShiftPressed))
                            if (popupKey) {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                    val last = slashRows.lastIndex
                                    when (event.key) {
                                        Key.DirectionUp -> slashIndex = (slashSelected - 1).coerceAtLeast(0)
                                        Key.DirectionDown -> slashIndex = (slashSelected + 1).coerceAtMost(last)
                                        Key.Tab -> slashIndex = if (event.isShiftPressed) (slashSelected + last) % (last + 1) else (slashSelected + 1) % (last + 1)
                                        Key.Escape -> slashDismissed = true
                                        else -> enter()
                                    }
                                }
                                true
                            } else if (!isEnter) false
                            else {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                    if (event.isShiftPressed) {
                                        val value = chat.input
                                        val start = value.selection.min
                                        chat.input = TextFieldValue(value.text.replaceRange(start, value.selection.max, "\n"), TextRange(start + 1))
                                    } else enter()
                                }
                                true // Consume both down and up; neither may insert a second newline/send.
                            }
                        },
                    shape = RoundedCornerShape(28.dp), maxLines = 5,
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { enter() }),
                    leadingIcon = {
                        Box {
                            IconButton(onClick = { chat.toolsMenuOpen = true }, modifier = Modifier.testTag("assistant_tools")) {
                                Icon(painterResource(R.drawable.ic_assistant_add), contentDescription = toolsDescription,
                                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                            }
                            DropdownMenu(expanded = chat.toolsMenuOpen, onDismissRequest = { chat.toolsMenuOpen = false },
                                shape = RoundedCornerShape(28.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.onPreviewKeyEvent(handleShortcut).testTag("assistant_tools_menu")) {
                                for (source in listOf(ChatSource.WEB, ChatSource.PHOTOS, ChatSource.NEWS, ChatSource.WIKIPEDIA) +
                                    (if (healthAvailable) listOf(ChatSource.HEALTH) else emptyList()) +
                                    (if (notesAvailable) listOf(ChatSource.NOTES) else emptyList())) {
                                    val interaction = remember { MutableInteractionSource() }
                                    DropdownMenuItem(text = { Text(stringResource(sourceLabel(source))) },
                                        leadingIcon = { Checkbox(checked = chat.source == source, onCheckedChange = null) },
                                        onClick = { chat.source = if (chat.source == source) ChatSource.NONE else source; chat.toolsMenuOpen = false },
                                        interactionSource = interaction,
                                        modifier = Modifier.highlightWhenActive(interaction).testTag(when (source) { ChatSource.PHOTOS -> "assistant_photos_option"; ChatSource.WIKIPEDIA -> "assistant_wikipedia_option"; ChatSource.HEALTH -> "assistant_health_option"; ChatSource.NOTES -> "assistant_notes_option"; ChatSource.NEWS -> "assistant_news_option"; else -> "assistant_web_search_option" }).semantics {
                                            role = Role.Checkbox; toggleableState = ToggleableState(chat.source == source)
                                        })
                                }
                                HorizontalDivider()
                                for (chip in MemoryChip.entries) {
                                    val interaction = remember { MutableInteractionSource() }
                                    DropdownMenuItem(text = { Text(stringResource(memoryChipLabel(chip))) },
                                        leadingIcon = { Checkbox(checked = chat.memoryChip == chip, onCheckedChange = null) },
                                        onClick = { chat.memoryChip = if (chat.memoryChip == chip) null else chip; chat.toolsMenuOpen = false },
                                        interactionSource = interaction,
                                        modifier = Modifier.highlightWhenActive(interaction).testTag("assistant_memory_option_${chip.name.lowercase()}").semantics {
                                            role = Role.Checkbox; toggleableState = ToggleableState(chat.memoryChip == chip)
                                        })
                                }
                            }
                        }
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    val requestId = newAttachmentPickerRequestId()
                                    activePickerRequest = requestId.value
                                    onAttachmentPickerRequested?.invoke(requestId)
                                    attachmentPicker.launch(attachmentPickerMimeTypes(Build.VERSION.SDK_INT))
                                },
                                enabled = canPickAttachment,
                                modifier = Modifier.testTag("assistant_attachment"),
                            ) {
                                Icon(painterResource(R.drawable.ic_assistant_attachment),
                                    contentDescription = stringResource(R.string.assistant_add_attachment),
                                    tint = MaterialTheme.colorScheme.primary)
                            }
                            when (composerTrailing(busy, showSend)) {
                                ComposerTrailing.STOP -> IconButton(
                                    onClick = onStop,
                                    enabled = canCancel,
                                    modifier = Modifier.testTag("assistant_stop"),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_stop_filled),
                                        contentDescription = stringResource(R.string.assistant_stop),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                // Same path as Enter/IME Send: slash highlight first, then the guarded submit.
                                ComposerTrailing.SEND -> IconButton(onClick = enter,
                                    enabled = canSubmit,
                                    modifier = Modifier.testTag("assistant_send")) {
                                    Icon(
                                        painterResource(R.drawable.ic_assistant_send),
                                        contentDescription = stringResource(R.string.assistant_send),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                ComposerTrailing.NONE -> Unit
                            }
                        }
                    }
                )
            }
            }
        }
    }
}

@Composable
private fun AttachmentPreview(preview: AttachmentComposerPreview, onRemove: () -> Unit) {
    val iconType = attachmentComposerIconType(preview.kind)
    val (icon, description) = when (iconType) {
        AttachmentComposerIconType.IMAGE -> R.drawable.ic_assistant_file_image to R.string.assistant_attachment_type_image
        AttachmentComposerIconType.DOCUMENT -> R.drawable.ic_assistant_file_document to R.string.assistant_attachment_type_document
        AttachmentComposerIconType.PDF -> R.drawable.ic_assistant_file_pdf to R.string.assistant_attachment_type_pdf
    }
    Surface(
        Modifier.fillMaxWidth().testTag("assistant_attachment_preview"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = stringResource(description),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp).testTag("assistant_attachment_type_${iconType.name.lowercase()}"),
            )
            Text(
                preview.displayName,
                Modifier.weight(1f).padding(start = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            IconButton(onClick = onRemove, modifier = Modifier.testTag("assistant_attachment_remove")) {
                Icon(
                    painterResource(R.drawable.ic_assistant_close),
                    contentDescription = stringResource(R.string.assistant_remove_attachment),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AttachmentPageRangeFields(
    range: AttachmentPageRangeUiState,
    enabled: Boolean,
    onChanged: (String, String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("assistant_attachment_page_range"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.assistant_attachment_page_range_hint, range.totalPages, range.maxSelectedPages),
            Modifier.testTag("assistant_attachment_page_range_hint"),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = range.firstPage,
                onValueChange = { if (isAttachmentPageEntry(it, range.totalPages)) onChanged(it, range.lastPage) },
                modifier = Modifier.weight(1f).testTag("assistant_attachment_page_from"),
                label = { Text(stringResource(R.string.assistant_attachment_page_from)) },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Text("–", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = range.lastPage,
                onValueChange = { if (isAttachmentPageEntry(it, range.totalPages)) onChanged(range.firstPage, it) },
                modifier = Modifier.weight(1f).testTag("assistant_attachment_page_through"),
                label = { Text(stringResource(R.string.assistant_attachment_page_through)) },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

private fun attachmentNoticeText(notice: AttachmentComposerNotice) = when (notice) {
    AttachmentComposerNotice.UNSUPPORTED -> R.string.assistant_attachment_unsupported
    AttachmentComposerNotice.PDF_REQUIRES_ANDROID_15 -> R.string.assistant_attachment_pdf_android_15
    AttachmentComposerNotice.FAILED -> R.string.assistant_attachment_failed
}

/** Ask Grace: quoted shared text + actions; nothing runs until a chip or a typed question + Enter. */
@Composable
private fun SharedBlockView(block: SharedBlock, reserve: Boolean, busy: Boolean, submissionBlocked: Boolean,
    onAction: (SharedAction) -> Unit, onDismiss: () -> Unit) {
    val usedChars = remember(block, reserve) { prepareShared(block.text, SharedAction.SUMMARIZE, "", reserve).takeIf { it.truncated }?.usedChars }
    val dismiss = stringResource(R.string.ask_grace_remove)
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("assistant_shared_block"),
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(block.text, Modifier.weight(1f).padding(top = 8.dp).testTag("assistant_shared_text"),
                    maxLines = 6, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("assistant_shared_remove").semantics { contentDescription = dismiss }) { Text("×") }
            }
            if (usedChars != null) Text(stringResource(R.string.ask_grace_truncated, usedChars), Modifier.testTag("assistant_shared_truncated"),
                style = MaterialTheme.typography.labelSmall)
            if (block.linkOnly) Text(stringResource(R.string.ask_grace_link_only), Modifier.testTag("assistant_shared_link_notice"),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((action, label) in listOf(SharedAction.SUMMARIZE to R.string.ask_grace_summarize,
                    SharedAction.EXPLAIN to R.string.ask_grace_explain, SharedAction.TRANSLATE to R.string.ask_grace_translate)) {
                    AssistChip(onClick = { onAction(action) }, enabled = !busy && !submissionBlocked,
                        label = { Text(stringResource(label)) },
                        modifier = Modifier.testTag("assistant_shared_${action.name.lowercase()}"))
                }
            }
        }
    }
}

/** App-owned freshness line of a News reply; relative time is computed when drawn. */
@Composable
private fun NewsStatusLine(turnId: Long, status: NewsStatus) {
    val now = System.currentTimeMillis()
    fun rel(at: Long) = android.text.format.DateUtils.getRelativeTimeSpanString(at, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString() // localized
    val text = when (status) {
        is NewsStatus.Fresh -> stringResource(R.string.assistant_news_fresh, rel(status.updatedAtMs))
        is NewsStatus.Cached -> stringResource(R.string.assistant_news_cached, if (status.updatedAtMs > 0) rel(status.updatedAtMs) else "?")
        NewsStatus.WebFallback -> stringResource(R.string.assistant_news_fallback)
    }
    Text(text, Modifier.padding(top = 8.dp).testTag("assistant_news_status:$turnId"), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun HealthStatusCard(turnId: Long, card: HealthCard) {
    var expanded by remember(turnId) { mutableStateOf(false) }
    val zone = remember { java.time.ZoneId.systemDefault() }
    val title = when (val f = card.freshness) {
        is HealthFreshness.Live -> stringResource(R.string.assistant_health_live, HealthEvidence.clock(f.retrievedAt, zone))
        is HealthFreshness.Cached -> stringResource(R.string.assistant_health_cached, HealthEvidence.time(f.retrievedAt, zone), f.start ?: "?", f.end ?: "?")
        is HealthFreshness.Unavailable -> stringResource(R.string.assistant_health_unavailable, f.reason)
    }
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("assistant_health_card:$turnId"),
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.testTag("assistant_health_status:$turnId"), style = MaterialTheme.typography.bodySmall)
            if (card.details.isNotBlank()) {
                if (expanded) Text(card.details, Modifier.testTag("assistant_health_details:$turnId"), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_health_expand:$turnId")) {
                    Text(stringResource(if (expanded) R.string.assistant_health_details_hide else R.string.assistant_health_details_show))
                }
            }
        }
    }
}

@Composable
private fun NotesProposalCard(turn: Long, p: NotesProposal, edit: (Long, Long, String, Boolean) -> Unit,
    add: (Long, Long) -> Unit, dismiss: (Long, Long) -> Unit) {
    val editable = p.state in listOf(NotesProposal.State.PENDING, NotesProposal.State.FAILED)
    val label = when {
        p.todo -> stringResource(R.string.notes_add_todo)
        p.target != null && !p.newNote -> stringResource(R.string.notes_append, p.target.title)
        else -> stringResource(R.string.notes_new_note)
    }
    val cancel = stringResource(R.string.assistant_cancel)
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("assistant_notes_proposal:$turn:${p.id}"),
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (editable) IconButton(onClick = { dismiss(turn, p.id) }, modifier = Modifier.semantics { contentDescription = cancel }) { Text("×") }
            }
            if (p.requestedTitle != null && p.target == null) Text(stringResource(R.string.notes_no_target, p.requestedTitle), style = MaterialTheme.typography.bodySmall)
            if (editable) {
                val description = stringResource(R.string.notes_text)
                OutlinedTextField(p.text, { edit(turn, p.id, it, p.newNote) }, label = { Text(description) }, maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("assistant_notes_text:$turn:${p.id}").semantics { contentDescription = description })
                if (p.target != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.notes_new_instead), Modifier.weight(1f))
                    val newInstead = stringResource(R.string.notes_new_instead)
                    Switch(p.newNote, { edit(turn, p.id, p.text, it) }, modifier = Modifier.testTag("assistant_notes_new:$turn:${p.id}").semantics { contentDescription = newInstead })
                }
                if (p.text.length > 1000) Text(stringResource(R.string.notes_text_limit), color = MaterialTheme.colorScheme.error)
                if (p.error.isNotBlank()) Text(p.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { add(turn, p.id) }, enabled = p.text.isNotBlank() && p.text.length <= 1000,
                    modifier = Modifier.testTag("assistant_notes_add:$turn:${p.id}")) { Text(stringResource(R.string.notes_add)) }
            } else {
                Text(p.text, style = MaterialTheme.typography.bodySmall)
                Text(stringResource(when (p.state) {
                    NotesProposal.State.ADDING -> R.string.notes_adding
                    NotesProposal.State.ADDED -> R.string.notes_added
                    else -> R.string.notes_dismissed
                }))
            }
        }
    }
}

private val MEMORY_DATE: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val MEMORY_DATE_TIME: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
private fun memoryEntryText(e: MemoryEntry): String {
    val zone = remember { java.time.ZoneId.systemDefault() }
    val saved = MEMORY_DATE.format(java.time.Instant.ofEpochMilli(e.validFrom).atZone(zone))
    val whenText = e.occurredAt?.takeIf { e.type == MemoryType.EVENT }
        ?.let { MEMORY_DATE_TIME.format(java.time.Instant.ofEpochMilli(it).atZone(zone)) + " · " }.orEmpty()
    val flags = (if (e.conflict) " · " + stringResource(R.string.memory_conflict) else "") +
        (if (e.status != MemoryStatus.ACTIVE) " · " + e.status.wire else "")
    return "${e.type.wire} · ${e.subject}: ${e.body} ($whenText$saved)$flags"
}

/** App-rendered memory cards: never model text and never part of model context. */
@Composable
private fun MemoryCardView(turnId: Long, card: MemoryCard, actions: MemoryActions) {
    val cancel = stringResource(R.string.assistant_cancel)
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("assistant_memory_card:$turnId"),
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (card) {
                is MemoryCard.Save -> MemorySaveCard(turnId, card, actions)
                is MemoryCard.Pick -> {
                    card.state.cards.forEachIndexed { i, e ->
                        TextButton(onClick = { actions.pick(turnId, i + 1) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_pick:$turnId:$i")) {
                            Text("${i + 1}. " + memoryEntryText(e), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton(onClick = { actions.cancel(turnId) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_cancel:$turnId")) { Text(cancel) }
                }
                is MemoryCard.Confirm -> {
                    Text(memoryEntryText(card.state.card), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { actions.confirm(turnId) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_confirm:$turnId")) {
                            Text(stringResource(R.string.memory_erase_confirm))
                        }
                        TextButton(onClick = { actions.cancel(turnId) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_cancel:$turnId")) { Text(cancel) }
                    }
                }
                is MemoryCard.Entries -> card.entries.forEachIndexed { i, e ->
                    Text("${i + 1}. " + memoryEntryText(e), Modifier.testTag("assistant_memory_entry:$turnId:$i"), style = MaterialTheme.typography.bodySmall)
                }
                is MemoryCard.Note -> Unit // the turn's response text carries the note
            }
        }
    }
}

@Composable
private fun MemorySaveCard(turnId: Long, card: MemoryCard.Save, actions: MemoryActions) {
    var type by remember(turnId, card.draft.type) { mutableStateOf(card.draft.type) }
    var subject by remember(turnId, card.draft.subject) { mutableStateOf(card.draft.subject) }
    var body by remember(turnId, card.draft.body) { mutableStateOf(card.draft.body) }
    var typeMenu by remember { mutableStateOf(false) }
    val draft = MemoryDraft(type, subject, body, card.draft.occurredAt)
    val zone = remember { java.time.ZoneId.systemDefault() }
    val subjectLabel = stringResource(R.string.memory_field_subject)
    val textLabel = stringResource(R.string.memory_field_text)
    Box {
        TextButton(onClick = { typeMenu = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_type:$turnId")) {
            Text(stringResource(R.string.memory_field_type, type.wire))
        }
        DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
            MemoryType.entries.forEach { t -> DropdownMenuItem(text = { Text(t.wire) }, onClick = { type = t; typeMenu = false; if (draft.type != t) actions.edit(turnId, draft.copy(type = t)) }) }
        }
    }
    OutlinedTextField(subject, { subject = it }, label = { Text(subjectLabel) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("assistant_memory_subject:$turnId").semantics { contentDescription = subjectLabel })
    OutlinedTextField(body, { body = it }, label = { Text(textLabel) }, maxLines = 5,
        modifier = Modifier.fillMaxWidth().testTag("assistant_memory_text:$turnId").semantics { contentDescription = textLabel })
    card.draft.occurredAt?.takeIf { type == MemoryType.EVENT }?.let {
        Text(stringResource(R.string.memory_field_when, MEMORY_DATE_TIME.format(java.time.Instant.ofEpochMilli(it).atZone(zone))), style = MaterialTheme.typography.bodySmall)
    }
    if (card.candidates.isNotEmpty()) {
        Text(stringResource(R.string.memory_replaces), style = MaterialTheme.typography.labelSmall)
        card.candidates.forEachIndexed { i, c ->
            val on = card.replaceId == c.entry.id
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = on, role = Role.Checkbox,
                onClick = { actions.toggleReplace(turnId, if (on) null else c.entry.id) }).testTag("assistant_memory_replace:$turnId:$i"),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = on, onCheckedChange = null)
                Text(memoryEntryText(c.entry), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (card.invalid) Text(stringResource(R.string.memory_invalid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { actions.save(turnId, draft) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_save:$turnId")) {
            Text(stringResource(R.string.memory_save))
        }
        TextButton(onClick = { actions.cancel(turnId) }, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_cancel:$turnId")) {
            Text(stringResource(R.string.assistant_cancel))
        }
    }
}

private fun passOutcomeLabel(o: PassOutcome): Int = when (o) {
    PassOutcome.CARDS -> R.string.memory_pass_cards
    PassOutcome.EMPTY -> R.string.memory_pass_empty
    PassOutcome.PARSE_FAILED -> R.string.memory_pass_parse_failed
    PassOutcome.ALL_FILTERED -> R.string.memory_pass_all_filtered
    PassOutcome.TOO_SHORT -> R.string.memory_pass_too_short
    PassOutcome.MODEL_UNAVAILABLE -> R.string.memory_pass_model_unavailable
    PassOutcome.TIMEOUT -> R.string.memory_pass_timeout
    PassOutcome.ERROR -> R.string.memory_pass_error
    PassOutcome.CANCELLED_SUBMIT -> R.string.memory_pass_cancelled_submit
    PassOutcome.CANCELLED_SWITCH -> R.string.memory_pass_cancelled_switch
    PassOutcome.CANCELLED_DISABLE -> R.string.memory_pass_cancelled_disable
    PassOutcome.CANCELLED_DISPOSE -> R.string.memory_pass_cancelled_dispose
    PassOutcome.SUPERSEDED -> R.string.memory_pass_superseded
}

@Composable
private fun MemorySettings(assistant: AssistantController) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<MemorySyncStatus?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SyncOutcome?>(null) }
    LaunchedEffect(refresh) { status = MemoryRuntime.get(context).status() }
    val zone = remember { java.time.ZoneId.systemDefault() }
    val text = when (val s = status) {
        null, MemorySyncStatus.LocalOnly -> stringResource(R.string.memory_status_local_only)
        is MemorySyncStatus.Synced -> stringResource(R.string.memory_status_synced, MEMORY_DATE_TIME.format(java.time.Instant.ofEpochMilli(s.at).atZone(zone)))
        is MemorySyncStatus.Pending -> stringResource(R.string.memory_status_pending, s.count)
    }
    Text(text, Modifier.testTag("assistant_memory_status"), style = MaterialTheme.typography.bodySmall)
    val suggestDescription = stringResource(R.string.memory_suggest_toggle)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(suggestDescription, Modifier.weight(1f))
        Switch(checked = assistant.suggestOnClose, onCheckedChange = assistant::suggestOnClose,
            modifier = Modifier.testTag("assistant_memory_suggest").semantics { contentDescription = suggestDescription })
    }
    Text(stringResource(R.string.memory_suggest_hint), style = MaterialTheme.typography.bodySmall)
    if (assistant.suggestOnClose) assistant.lastPass?.let { r ->
        val outcome = stringResource(passOutcomeLabel(r.outcome), r.count)
        val whenText = MEMORY_DATE_TIME.format(java.time.Instant.ofEpochMilli(r.at).atZone(zone))
        Text(stringResource(R.string.memory_suggest_last, outcome, r.elapsedMs / 1000.0, whenText),
            Modifier.testTag("assistant_memory_last_pass"), style = MaterialTheme.typography.bodySmall)
    }
    Button(enabled = !syncing, modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_memory_sync"), onClick = {
        syncing = true; result = null
        scope.launch {
            result = MemoryRuntime.get(context).syncLocalNow()
            syncing = false; refresh++
        }
    }) { Text(stringResource(if (syncing) R.string.memory_sync_running else R.string.memory_sync_now)) }
    result?.let {
        Text(stringResource(when (it) {
            SyncOutcome.Synced -> R.string.memory_sync_result_synced
            SyncOutcome.Failed -> R.string.memory_sync_result_failed
            SyncOutcome.LocalOnly -> R.string.memory_sync_result_local_only
        }), Modifier.testTag("assistant_memory_sync_result"), style = MaterialTheme.typography.bodySmall)
    }
    HelpSection(stringResource(R.string.memory_help_title), "assistant_memory_help_toggle", "assistant_memory_help") {
        Text(stringResource(R.string.memory_help_body), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.memory_sql_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.memory_sql_warning), style = MaterialTheme.typography.bodySmall)
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, sql) in listOf(R.string.memory_sql_list to MemorySql.LIST, R.string.memory_sql_purge_one to MemorySql.PURGE_ONE,
                    R.string.memory_sql_purge_all to MemorySql.PURGE_ALL, R.string.memory_sql_tombstones to MemorySql.TOMBSTONES)) {
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                    Text(sql, Modifier.horizontalScroll(rememberScrollState()), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall, softWrap = false)
                }
            }
        }
    }
}

/** Collapsed-by-default toggle row; also used by magic/ keyboard help. */
@Composable
internal fun HelpSection(title: String, toggleTag: String, contentTag: String, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(toggleTag)
        .semantics { stateDescription = if (open) "expanded" else "collapsed" }) {
        Text((if (open) "▾ " else "▸ ") + title, Modifier.fillMaxWidth())
    }
    if (open) Column(Modifier.testTag(contentTag), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun HealthSettings() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val vault = remember(context) { HealthVault.create(context) }
    var saved by remember { mutableStateOf(runCatching { vault.tokenSaved() }.getOrDefault(false)) }
    var field by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(if (saved) context.getString(R.string.assistant_health_status_saved) else "") }
    var checking by remember { mutableStateOf(false) }
    val tokenDescription = stringResource(R.string.assistant_health_token)
    Text(stringResource(R.string.assistant_health_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.assistant_health_hint), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(value = field, onValueChange = { field = it.trim() }, singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        label = { Text(tokenDescription) },
        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("assistant_health_token").semantics { contentDescription = tokenDescription })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = !checking && field.isNotEmpty(), modifier = Modifier.testTag("assistant_health_save"), onClick = {
            val token = field
            if (!vault.saveToken(token)) { status = context.getString(R.string.assistant_health_status_invalid); return@Button }
            field = ""; saved = true; checking = true
            MemoryRuntime.get(context).syncSoon() // notes queued before a token existed
            status = context.getString(R.string.assistant_health_status_saved)
            scope.launch {
                status = try {
                    val reply = HealthMcpClient().verify(token)
                    context.getString(R.string.assistant_health_status_connected, reply.optString("latest_metric_date").ifBlank { "—" })
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: HealthFailure.Unauthorized) { vault.wipeCache(); vault.markRejected(token); context.getString(R.string.assistant_health_status_rejected) }
                catch (_: Exception) { context.getString(R.string.assistant_health_status_unreachable) }
                checking = false
            }
        }) { Text(stringResource(R.string.assistant_health_save)) }
        TextButton(enabled = saved && !checking, modifier = Modifier.testTag("assistant_health_remove"), onClick = {
            vault.removeToken(); saved = false; field = ""; status = context.getString(R.string.assistant_health_status_removed)
        }) { Text(stringResource(R.string.assistant_health_remove)) }
    }
    if (status.isNotBlank()) Text(status, Modifier.testTag("assistant_health_token_status"), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun WebSourceCard(turnId: Long, index: Int, number: Int, source: WebSource, uriHandler: androidx.compose.ui.platform.UriHandler) {
    var expanded by remember(turnId, index) { mutableStateOf(false) }
    var titleOverflow by remember(source.title) { mutableStateOf(false) }
    var excerptOverflow by remember(source.content) { mutableStateOf(false) }
    val showMore = stringResource(R.string.assistant_source_show_more)
    val showLess = stringResource(R.string.assistant_source_show_less)
    val openSource = stringResource(R.string.assistant_source_open)
    val expandedLabel = stringResource(R.string.assistant_source_expanded)
    val collapsedLabel = stringResource(R.string.assistant_source_collapsed)
    val host = runCatching { URI(source.url).host.orEmpty() }.getOrDefault("")
    val date = formatPublishedDate(source.publishedDate)
    val metadata = listOf(host, date.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
    Surface(
        Modifier.fillMaxWidth().testTag("assistant_source_card:$turnId:$index"),
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("[$number] ${source.title}", Modifier.testTag("assistant_source_title:$turnId:$index"),
                style = MaterialTheme.typography.titleSmall,
                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { titleOverflow = it.hasVisualOverflow })
            if (metadata.isNotBlank()) Text(metadata, Modifier.testTag("assistant_source_metadata:$turnId:$index"),
                style = MaterialTheme.typography.bodySmall)
            Text(source.content, Modifier.testTag("assistant_source_excerpt:$turnId:$index"),
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { excerptOverflow = it.hasVisualOverflow })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (expanded || titleOverflow || excerptOverflow) {
                    val label = if (expanded) showLess else showMore
                    TextButton(onClick = { expanded = !expanded },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_source_expand:$turnId:$index")
                            .semantics { contentDescription = label; stateDescription = if (expanded) expandedLabel else collapsedLabel }) {
                        Text(label)
                    }
                }
                TextButton(onClick = { if (WebSource.safeUrl(source.url)) runCatching { uriHandler.openUri(source.url) } },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("assistant_source_open:$turnId:$index")
                        .semantics { contentDescription = openSource }) {
                    Text(openSource)
                }
            }
        }
    }
}

@Composable
fun AssistantSettings(modifier: Modifier = Modifier, onNewsCategory: () -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val assistant = remember(context) { AssistantController(context, scope) }
    DisposableEffect(assistant) { onDispose { assistant.close() } }
    val homeButtonDescription = stringResource(R.string.assistant_show_home_button)
    val sendButtonDescription = stringResource(R.string.assistant_show_send_button)
    var picking by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<AssistantModel?>(null) }
    fun gb(model: AssistantModel) = String.format(java.util.Locale.getDefault(), "%.1f", model.bytes / 1e9)
    Column(modifier.keepScreenOnWhile(assistant.downloading).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.assistant_title), style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.assistant_enable), Modifier.weight(1f))
            Switch(checked = assistant.enabled, onCheckedChange = assistant::enable, modifier = Modifier.testTag("assistant_enable"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(homeButtonDescription, Modifier.weight(1f))
            Switch(checked = assistant.homeButtonVisible, onCheckedChange = assistant::showHomeButton,
                modifier = Modifier.testTag("assistant_show_home_button").semantics { contentDescription = homeButtonDescription })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(sendButtonDescription, Modifier.weight(1f))
            Switch(checked = assistant.sendButtonVisible, onCheckedChange = assistant::showSendButton,
                modifier = Modifier.testTag("assistant_show_send_button").semantics { contentDescription = sendButtonDescription })
        }
        TextButton(enabled = !assistant.busy, onClick = { picking = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("assistant_model_picker")) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.assistant_model_title), style = MaterialTheme.typography.bodySmall)
                Text(assistant.selected.label, Modifier.testTag("assistant_model_${assistant.selected.name}"), style = MaterialTheme.typography.titleMedium)
            }
        }
        Text(if (assistant.ready()) stringResource(R.string.assistant_ready) else "${gb(assistant.selected)} GB")
        if (!assistant.ready()) Button(enabled = !assistant.busy, onClick = { assistant.download(assistant.selected, "") }) {
            Text(stringResource(R.string.assistant_download))
        } else TextButton(enabled = !assistant.busy, onClick = { assistant.delete(assistant.selected) }) {
            Text(stringResource(R.string.assistant_delete))
        }
        if (assistant.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (assistant.canCancel) TextButton(onClick = assistant::cancel) { Text(stringResource(R.string.assistant_cancel)) }
        }
        Text(assistant.status, Modifier.testTag("assistant_download_status"))
        HorizontalDivider()
        val newsCount = rememberNewsActiveCount()
        TextButton(onClick = onNewsCategory, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("assistant_news_category")) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.news_category_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.news_category_summary, newsCount), style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider()
        HealthSettings()
        HorizontalDivider()
        Text(stringResource(R.string.memory_title), style = MaterialTheme.typography.titleMedium)
        MemorySettings(assistant)
        HorizontalDivider()
        HelpSection(stringResource(R.string.assistant_help_title), "assistant_help_toggle", "assistant_help") {
            Text(stringResource(R.string.assistant_privacy), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.assistant_show_home_button_hint), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.assistant_chat_hint), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.assistant_direct_actions), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text(stringResource(R.string.assistant_model_picker_title)) },
        text = {
            Column(Modifier.selectableGroup()) {
                AssistantModel.entries.forEach { model ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("assistant_model_option_${model.name}")
                        .selectable(selected = model == assistant.selected, role = Role.RadioButton, onClick = {
                            picking = false
                            if (model != assistant.selected) pending = model
                        }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = model == assistant.selected, onClick = null)
                        Text(stringResource(R.string.assistant_model_option, model.label, gb(model), stringResource(model.note)),
                            Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.assistant_cancel)) } },
    )
    pending?.let { target ->
        val installed = assistant.files.hasAnyModel()
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.assistant_model_switch_title)) },
            text = {
                Text(if (installed) stringResource(R.string.assistant_model_switch_confirm, assistant.selected.label, target.label, gb(target))
                else stringResource(R.string.assistant_model_download_confirm, target.label, gb(target)))
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("assistant_model_confirm"), onClick = { pending = null; assistant.switchModel(target) }) {
                    Text(stringResource(if (installed) R.string.assistant_model_switch_action else R.string.assistant_model_download_action))
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.assistant_cancel)) } },
        )
    }
}

internal enum class ComposerTrailing { STOP, SEND, NONE }

/** Busy always wins (Stop must stay reachable); otherwise the Send preference decides. */
internal fun composerTrailing(busy: Boolean, showSend: Boolean) = if (busy) ComposerTrailing.STOP else if (showSend) ComposerTrailing.SEND else ComposerTrailing.NONE
