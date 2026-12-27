package id.ai.aria.feature.chat

import android.Manifest
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import id.ai.aria.data.changes.ReplyChanges
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import id.ai.aria.feature.models.ModelPickerSheet
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Add
import id.ai.aria.App
import id.ai.aria.R
import id.ai.aria.assistant.AttachMenuLayer
import id.ai.aria.assistant.AttachMenuState
import id.ai.aria.assistant.AttachPage
import id.ai.aria.data.settings.AttachMenuStyle
import id.ai.aria.data.settings.ChangesStyle
import id.ai.aria.data.settings.ChatHeaderStyle
import id.ai.aria.data.settings.TypingStyle
import id.ai.aria.conversation.ApprovalDecision
import id.ai.aria.feature.chat.lightbox.LightboxHost
import id.ai.aria.data.files.LibraryLocation
import id.ai.aria.ui.text.QuoteMarks
import id.ai.aria.ui.components.AgentAvatar
import id.ai.aria.ui.components.appViewModel
import id.ai.aria.ui.components.copyText
import id.ai.aria.ui.navigation.SlideBackHandler
import id.ai.aria.ui.text.UiText
import id.ai.aria.ui.text.asString
import id.ai.aria.ui.text.resolve
import id.ai.aria.voice.DictationState
import id.ai.aria.voice.DictationViewModel
import id.ai.aria.ui.avatar.AvatarHandoff
import id.ai.aria.ui.avatar.KnockoutStage
import id.ai.aria.ui.avatar.ProvideAgentLook
import id.ai.aria.ui.avatar.TypingAttention
import id.ai.aria.ui.avatar.knockoutArea
import id.ai.aria.ui.avatar.knockoutObstacle
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    chatId: String?,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenFolder: (LibraryLocation) -> Unit,
    focusMessageId: String? = null,
) {
    var incognito by rememberSaveable { mutableStateOf(false) }
    val viewModel = appViewModel(key = "chat-$chatId-$incognito") { container ->
        val space = container.chatSpace(incognito)
        ChatViewModel(
            chatId, focusMessageId, space.chats, space.runner, space.attachments, container.approvals, container.prompts, container.settings,
            container.modelCatalog, container.applicationScope, container::newSpeechSynthesizer, incognito = incognito,
            history = container.fileHistory, rollback = container.changeRollback,
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val error by viewModel.errors.collectAsStateWithLifecycle()
    val speechError by viewModel.speechError.collectAsStateWithLifecycle()
    val speakingId by viewModel.speakingId.collectAsStateWithLifecycle()
    val changes by viewModel.changes.collectAsStateWithLifecycle()
    var reviewing by remember { mutableStateOf<String?>(null) }
    var lastReviewed by remember { mutableStateOf<String?>(null) }
    if (reviewing != null) lastReviewed = reviewing
    var askingAboutFiles by remember { mutableStateOf<Pair<String, String>?>(null) }
    val prompt by viewModel.pendingPrompt.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf(viewModel.draft()) }
    val updateInput = { text: String ->
        input = text
        viewModel.saveDraft(text)
    }
    var pickingModel by rememberSaveable { mutableStateOf(false) }
    var reverting by rememberSaveable { mutableStateOf(false) }
    var sendCount by remember { mutableIntStateOf(0) }
    var revertingTo by rememberSaveable { mutableStateOf<String?>(null) }
    var showingContext by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var stashedDraft by rememberSaveable { mutableStateOf("") }
    val attachMenu = remember { AttachMenuState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val library = (context.applicationContext as App).container.library
    val typingAttention = remember { TypingAttention() }
    val knockout = remember { KnockoutStage() }
    val handoff = remember { AvatarHandoff() }
    val sendEntrance = remember { SendEntrance() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { knockout.abort() }
    val hasMessages = state.messages.isNotEmpty()
    val density = LocalDensity.current
    var composerHeight by remember { mutableStateOf(ComposerClearance) }
    LaunchedEffect(hasMessages) {
        if (chatId == null && hasMessages && !knockout.isPlaying) handoff.play()
    }
    val pickAttachment = rememberAttachPicker(viewModel::attach)
    val composerFocus = remember { FocusRequester() }
    LaunchedEffect(editingId) {
        if (editingId != null) runCatching { composerFocus.requestFocus() }
    }
    val startEdit = { message: ChatItem.User ->
        if (editingId == null) stashedDraft = input
        editingId = message.id
        updateInput(message.content)
    }
    val finishEdit = {
        editingId = null
        updateInput(stashedDraft)
        stashedDraft = ""
    }
    val selectVersion = { messageId: String ->
        if (editingId != null) finishEdit()
        viewModel.selectVersion(messageId)
    }
    val openPanel = {
        keyboard?.hide()
        focusManager.clearFocus()
        attachMenu.open()
    }
    val compactAttachMenu: @Composable ColumnScope.(() -> Unit) -> Unit = { close ->
        CompactAttachItems(
            onSource = { source ->
                close()
                pickAttachment(source)
            },
            onAppFiles = {
                close()
                attachMenu.open(AttachPage.APP_FILES)
            },
        )
    }
    SlideBackHandler(enabled = attachMenu.isOpen, back = attachMenu.slide) {
        attachMenu.back()
        if (attachMenu.isOpen) attachMenu.slide.release()
    }
    BackHandler(enabled = editingId != null && !attachMenu.isOpen) { finishEdit() }
    var confirmingLeave by rememberSaveable { mutableStateOf(false) }
    val needsLeaveConfirmation = state.incognito && hasMessages
    val leave = { if (needsLeaveConfirmation) confirmingLeave = true else onBack() }
    BackHandler(enabled = needsLeaveConfirmation && editingId == null && !attachMenu.isOpen) { confirmingLeave = true }
    if (confirmingLeave) {
        IncognitoLeaveDialog(onConfirm = { confirmingLeave = false; onBack() }, onDismiss = { confirmingLeave = false })
    }
    val activity = LocalActivity.current
    val screenProtected = state.incognito && state.blockScreenshots
    DisposableEffect(screenProtected) {
        if (screenProtected) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (screenProtected) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val dictationModel = appViewModel(key = "dictation-$chatId") { DictationViewModel(it.newVoiceRecorder(), it.transcriptions, it.settings) }
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) dictationModel.start() else dictationModel.fail(UiText.Resource(R.string.dictation_error_microphone_denied))
    }
    val dictation = rememberDictationControls(
        model = dictationModel,
        onTranscript = {
            updateInput(appendDictated(input, it))
            viewModel.noteDictation()
        },
        onPermissionMissing = { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) },
    )

    LaunchedEffect(error) {
        error?.let {
            snackbarHost.showSnackbar(it.resolve(context))
            viewModel.consumeError()
        }
    }

    speechError?.let { SpeechErrorDialog(it, onDismiss = viewModel::consumeSpeechError) }

    askingAboutFiles?.let { (messageId, text) ->
        RewindDialog(
            title = stringResource(R.string.rewind_title_edit),
            changedFiles = PendingFileChanges.countAfter(state.messages, changes, messageId),
            onCancel = { askingAboutFiles = null },
            onKeepFiles = { askingAboutFiles = null; viewModel.edit(messageId, text); finishEdit() },
            onRevertFiles = { askingAboutFiles = null; viewModel.edit(messageId, text, undoFiles = true); finishEdit() },
        )
    }

    revertingTo?.let { messageId ->
        RewindDialog(
            title = stringResource(R.string.rewind_title_revert),
            changedFiles = PendingFileChanges.countAfter(state.messages, changes, messageId),
            onCancel = { revertingTo = null },
            onKeepFiles = { revertingTo = null; viewModel.revert(messageId, restoreFiles = false) { text -> updateInput(text) } },
            onRevertFiles = { revertingTo = null; viewModel.revert(messageId, restoreFiles = true) { text -> updateInput(text) } },
        )
    }

    if (pickingModel) {
        ModelPickerSheet(
            model = state.selection,
            agentId = state.agentId,
            onSelectModel = viewModel::selectModel,
            onSelectAgent = viewModel::selectAgent,
            onDismiss = { pickingModel = false },
            mode = state.mode,
            onSelectMode = viewModel::selectMode,
        )
    }

    val contextMeter = state.context
    if (showingContext && contextMeter != null) {
        ContextSheet(contextMeter, load = viewModel::contextBreakdown, loadUsage = viewModel::chatUsage, onChangeLimit = viewModel::setContextWindow, onDismiss = { showingContext = false })
    }

    val referenceNavigation = remember(onOpenChat, onOpenFolder) { ReferenceNavigation(onOpenChat, onOpenFolder) }
    val latestInput by rememberUpdatedState(input)
    val latestUpdateInput by rememberUpdatedState(updateInput)
    val quoteIntoComposer: (String) -> Unit = remember {
        { quote ->
            latestUpdateInput(QuoteMarks.appended(latestInput, quote))
            composerFocus.requestFocus()
        }
    }
    ProvideAgentLook(state.agentId) {
        LightboxHost {
            CompositionLocalProvider(LocalReferenceNavigation provides referenceNavigation, LocalQuoteSink provides quoteIntoComposer) {
                Box(Modifier.fillMaxSize()) {
                    val compactHeader = state.header == ChatHeaderStyle.COMPACT
                    val headerClearance = if (compactHeader) compactHeaderHeight() else 0.dp
                    val topBar: @Composable (Modifier) -> Unit = { barModifier ->
                        ChatTopBar(
                            title = state.title.asString(),
                            state = state,
                            onBack = leave,
                            onPickModel = { pickingModel = true },
                            onOpenContext = { showingContext = true },
                            onRename = viewModel::rename,
                            onDelete = { if (state.incognito) onBack() else { viewModel.delete(); onBack() } },
                            onLookChange = viewModel::setLook,
                            modifier = barModifier,
                            onToggleIncognito = { incognito = !incognito }.takeIf { chatId == null && !state.isStarted },
                        )
                    }
                    Scaffold(
                        topBar = { if (!compactHeader) topBar(Modifier) },
                        snackbarHost = { SnackbarHost(snackbarHost) },
                        contentWindowInsets = if (compactHeader) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding().knockoutArea(knockout)) {
                            val isEmpty = state.messages.isEmpty()
                            if (!isEmpty) {
                                MessageList(
                                    messages = state.messages,
                                    showUsage = state.showTokenUsage,
                                    typing = state.typing,
                                    speakingId = speakingId,
                                    onRegenerate = viewModel::regenerate,
                                    onContinue = viewModel::continueReply,
                                    onToggleSpeech = viewModel::toggleSpeech,
                                    onSend = viewModel::send,
                                    onApproval = viewModel::respondToApproval,
                                    bottomPadding = composerHeight + COMPOSER_GAP,
                                    topPadding = headerClearance,
                                    scrollButtonPadding = composerHeight,
                                    focusItemId = state.focusItemId,
                                    onFocusShown = viewModel::focusShown,
                                    avatarHandoff = handoff,
                                    sendEntrance = sendEntrance,
                                    onEdit = startEdit.takeUnless { state.isStreaming },
                                    onSelectVersion = selectVersion.takeUnless { state.isStreaming },
                                    changes = changes,
                                    changesStyle = state.changesStyle,
                                    onOpenChanges = { reviewing = it },
                                    onLoadEarlier = viewModel::loadEarlier,
                                    canSpeak = state.canSpeak,
                                    sendSignal = sendCount,
                                )
                            }
                            if (isEmpty || handoff.isActive) {
                                EmptyConversation(
                                    Modifier.align(Alignment.Center).padding(top = headerClearance),
                                    interactive = isEmpty,
                                    typing = typingAttention,
                                    listeningLevel = dictation.listeningLevel(),
                                    knockout = knockout,
                                    handoff = handoff,
                                )
                            }
                            val composerModifier = Modifier
                                .align(Alignment.BottomCenter)
                                .onSizeChanged { composerHeight = with(density) { it.height.toDp() } }
                                .knockoutObstacle(knockout, COMPOSER_OBSTACLE)
                                .background(MaterialTheme.colorScheme.surface)
                                .navigationBarsPadding()
                                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)
                            val asked = prompt
                            if (asked != null) {
                                PromptPanel(asked, onAnswer = { viewModel.answerPrompt(asked, it) }, modifier = composerModifier)
                            } else {
                                Column(composerModifier) {
                                    state.compactOffer?.let { used -> CompactOffer(used, onCompact = viewModel::compact, onDismiss = viewModel::dismissCompactOffer) }
                                    if (editingId != null) EditBanner(onCancel = finishEdit)
                                    ChatInput(
                                        text = input,
                                        skills = rememberSlashCommands(),
                                        onTextChange = updateInput,
                                        isStreaming = state.isStreaming,
                                        canSend = state.canSend(input),
                                        onSend = {
                                            val editing = editingId
                                            if (editing != null) {
                                                if (PendingFileChanges.countAfter(state.messages, changes, editing) > 0) {
                                                    askingAboutFiles = editing to input
                                                } else {
                                                    viewModel.edit(editing, input)
                                                    finishEdit()
                                                }
                                            } else if (SlashCommands.builtin(input) != null) {
                                                if (SlashCommands.builtin(input) == SlashCommands.COMPACT) viewModel.compact() else reverting = true
                                                updateInput("")
                                            } else {
                                                if (!state.isStreaming) sendEntrance.arm()
                                                sendCount++
                                                viewModel.send(input)
                                                updateInput("")
                                            }
                                        },
                                        onStop = viewModel::stop,
                                        steerable = true,
                                        queue = QueueControls(
                                            items = state.queued,
                                            onEdit = { message -> viewModel.recallQueued(message.id)?.let { updateInput(if (input.isBlank()) it else "$input\n$it") } },
                                            onCancel = { message -> viewModel.discardQueued(message.id) },
                                        ),
                                        attachments = state.pendingAttachments,
                                        isImporting = state.isImporting,
                                        onAttach = openPanel.takeIf { state.attachMenu == AttachMenuStyle.PANEL },
                                        attachIcon = MaterialSymbols.Rounded.Add,
                                        attachMenu = compactAttachMenu.takeIf { state.attachMenu == AttachMenuStyle.COMPACT },
                                        onRemoveAttachment = viewModel::removeAttachment,
                                        onPasteImages = viewModel::attach,
                                        dictation = dictation,
                                        focusRequester = composerFocus,
                                        onLetterTyped = typingAttention::onLetter,
                                    )
                                }
                            }
                            if (compactHeader) topBar(Modifier.align(Alignment.TopCenter))
                        }
                    }
                    AnimatedVisibility(
                        visible = reviewing != null,
                        enter = slideInHorizontally { it / 3 } + fadeIn(),
                        exit = slideOutHorizontally { it / 3 } + fadeOut(),
                    ) {
                        ChangesReview(
                            changes = lastReviewed?.let(changes::get),
                            loadDiff = viewModel::diffOf,
                            plan = viewModel::planChanges,
                            apply = viewModel::applyChanges,
                            onClose = { reviewing = null },
                        )
                    }
                    if (reverting) {
                        val users = state.messages.filterIsInstance<ChatItem.User>().asReversed()
                        RevertSheet(
                            messages = users,
                            filesAfter = { id -> PendingFileChanges.countAfter(state.messages, changes, id) },
                            loadChanges = viewModel::changesAfter,
                            loadDiff = viewModel::diffOf,
                            onRevert = { id ->
                                reverting = false
                                if (PendingFileChanges.countAfter(state.messages, changes, id) > 0) {
                                    revertingTo = id
                                } else {
                                    viewModel.revert(id, restoreFiles = false) { text -> updateInput(text) }
                                }
                            },
                            onDismiss = { reverting = false },
                        )
                    }
                    AttachMenuLayer(
                        menu = attachMenu,
                        library = library,
                        onSource = { source ->
                            attachMenu.close()
                            pickAttachment(source)
                        },
                        onPickFiles = { files ->
                            attachMenu.close()
                            viewModel.attachFiles(files)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun MessageList(
    messages: List<ChatItem>,
    showUsage: Boolean,
    typing: TypingStyle,
    speakingId: String?,
    onRegenerate: (ChatItem.Reply) -> Unit,
    onContinue: () -> Unit,
    onToggleSpeech: (ChatItem.Reply) -> Unit,
    onSend: (String) -> Unit,
    onApproval: (ToolCallUi, ApprovalDecision) -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    bottomPadding: Dp = ComposerClearance,
    topPadding: Dp = 0.dp,
    scrollButtonPadding: Dp = bottomPadding,
    focusItemId: String? = null,
    onFocusShown: () -> Unit = {},
    avatarHandoff: AvatarHandoff? = null,
    sendEntrance: SendEntrance? = null,
    onEdit: ((ChatItem.User) -> Unit)? = null,
    onSelectVersion: ((String) -> Unit)? = null,
    changes: Map<String, ReplyChanges> = emptyMap(),
    changesStyle: ChangesStyle = ChangesStyle.COMPACT,
    onOpenChanges: ((String) -> Unit)? = null,
    onLoadEarlier: (() -> Unit)? = null,
    canSpeak: Boolean = true,
    sendSignal: Int = 0,
) {
    val handoffTargetId = if (avatarHandoff?.isActive == true) messages.firstOrNull { it is ChatItem.Reply }?.id else null
    val newestId = messages.lastOrNull()?.id
    val newestUserId = messages.lastOrNull { it is ChatItem.User }?.id
    val listState = rememberLazyListState()
    val scrollProbe = remember { ScrollProbe(initialImmediate = true) }
    var probeImmediate by remember { mutableStateOf(true) }
    var probeSession by remember { mutableIntStateOf(1) }
    var probeCopied by remember { mutableStateOf(false) }
    val anchor = rememberScrollAnchor(listState, scrollProbe)
    val atBottom by remember(anchor) { derivedStateOf { anchor.isAtBottom } }
    val scope = rememberCoroutineScope()
    val flash = remember { Animatable(0f) }
    var flashing by remember { mutableStateOf<String?>(null) }
    var versionJump by remember { mutableStateOf<VersionJump?>(null) }
    val flashColor = MaterialTheme.colorScheme.primaryContainer
    // Long finished replies flatten into per-segment rows; everything else is
    // one row. Spacing rides on each row (gapAboveDp) instead of the list
    // arrangement, reproducing 20.dp between messages and 8.dp inside a reply.
    val segmentCache = remember { ReplySegmentCache() }
    val hasOnOpenChanges = onOpenChanges != null
    val rows = remember(messages, changes, changesStyle, hasOnOpenChanges) {
        val changesBlockIds = if (changesStyle == ChangesStyle.BLOCK && hasOnOpenChanges) changes.keys else emptySet()
        ChatRows.flatten(messages, changesBlockIds, segmentCache)
    }
    val rowsReversed = remember(rows) { rows.asReversed() }
    val latestRowsReversed by rememberUpdatedState(rowsReversed)
    val newestRowKey = rowsReversed.firstOrNull()?.takeIf { it.messageId == newestId }?.key
    LaunchedEffect(rows.size, newestRowKey) {
        scrollProbe.rowsChanged(rows.size, newestRowKey?.let(ScrollProbe::hash) ?: 0L)
    }
    LaunchedEffect(listState, scrollProbe) {
        var wasScrolling = false
        snapshotFlow { listState.layoutInfo to listState.isScrollInProgress }.collect { (info, scrolling) ->
            val first = info.visibleItemsInfo.firstOrNull()
            val last = info.visibleItemsInfo.lastOrNull()
            if (scrolling || wasScrolling) {
                scrollProbe.frame(
                    tNanos = ScrollProbe.nowNanos(),
                    firstVisibleIndex = first?.index ?: -1,
                    firstVisibleOffset = first?.offset ?: 0,
                    totalItems = info.totalItemsCount,
                    isScrollInProgress = scrolling,
                    visibleCount = info.visibleItemsInfo.size,
                    lastVisibleIndex = last?.index ?: -1,
                    firstVisibleSize = first?.size ?: 0,
                    lastVisibleSize = last?.size ?: 0,
                    firstVisibleKeyHash = first?.key?.toString()?.let(ScrollProbe::hash) ?: 0L,
                    lastVisibleKeyHash = last?.key?.toString()?.let(ScrollProbe::hash) ?: 0L,
                )
            }
            wasScrolling = scrolling
        }
    }
    LaunchedEffect(messages, versionJump) {
        val jump = versionJump ?: return@LaunchedEffect
        val index = ChatRows.revealIndex(latestRowsReversed, jump.targetId)
        if (index >= 0) {
            listState.scrollToItem(index, -jump.offset)
            versionJump = null
        }
    }
    val newestState = rememberUpdatedState(newestId)
    LaunchedEffect(sendSignal) {
        if (sendSignal == 0 || !anchor.isAtBottom) return@LaunchedEffect
        val following = launch { snapshotFlow { newestState.value }.drop(1).collect { listState.scrollToItem(0) } }
        listState.interactionSource.interactions.first { it is DragInteraction.Start }
        following.cancel()
    }
    suspend fun reveal(target: String) {
        val index = ChatRows.revealIndex(latestRowsReversed, target)
        if (index < 0) return
        listState.animateScrollToItem(index)
        flashing = target
        flash.snapTo(1f)
        flash.animateTo(0f, tween(FOCUS_FLASH_MS))
        flashing = null
    }
    LaunchedEffect(focusItemId) {
        val target = focusItemId ?: return@LaunchedEffect
        reveal(target)
        onFocusShown()
    }
    var quoteTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(quoteTarget) {
        val target = quoteTarget ?: return@LaunchedEffect
        reveal(target)
        quoteTarget = null
    }
    val latestMessages by rememberUpdatedState(messages)
    val quoteJump = remember {
        { quote: String, fromId: String ->
            val source = QuoteSource.find(latestMessages, quote, fromId)
            if (source != null) quoteTarget = source
            source != null
        }
    }
    Box(modifier) {
        CompositionLocalProvider(LocalQuoteJump provides quoteJump) {
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp + topPadding, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.Bottom),
        ) {
            items(rowsReversed, key = { it.key }) { row ->
                val keepingPlace = remember(anchor, row.key) { anchor.keepingPlace(row.key) }
                val probeSlotId = remember { scrollProbe.nextSlotId() }
                val probeKeyHash = remember(row.key) { ScrollProbe.hash(row.key) }
                DisposableEffect(row.key, probeSlotId) {
                    scrollProbe.rowEnter(probeSlotId, row.probeType(), row.probeSegmentIndex(), probeKeyHash)
                    onDispose {
                        scrollProbe.rowExit(probeSlotId, row.probeType(), row.probeSegmentIndex(), probeKeyHash)
                    }
                }
                val placed = Modifier
                    .animateItem(fadeOutSpec = null, placementSpec = null)
                    .then(anchor.shifted)
                    .then(if (row.key == newestRowKey) keepingPlace else Modifier)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        scrollProbe.rowHeight(
                            probeSlotId,
                            row.probeType(),
                            row.probeSegmentIndex(),
                            size.height,
                            probeKeyHash,
                        )
                    }
                    .padding(top = row.gapAboveDp.dp)
                    .then(
                        if (row.messageId == flashing) {
                            Modifier.drawBehind {
                                drawRoundRect(flashColor.copy(alpha = flash.value), cornerRadius = CornerRadius(FOCUS_CORNER.toPx()))
                            }
                        } else {
                            Modifier
                        },
                    )
                Box(placed) {
                    when (row) {
                        is ChatRow.User -> UserMessage(
                            row.item,
                            Modifier.sentEntrance(sendEntrance, row.item.id == newestUserId, row.item.id),
                            onEdit = onEdit,
                            onSelectVersion = onSelectVersion?.let { select ->
                                { target ->
                                    versionJump = listState.versionJump(from = row.item.id, target = target)
                                    select(target)
                                }
                            },
                        )
                        is ChatRow.Compaction -> CompactionDivider(row.item)
                        is ChatRow.LoadEarlier -> LoadEarlierRow(onClick = { onLoadEarlier?.invoke() })
                        is ChatRow.WholeReply -> AssistantReply(
                            row.reply,
                            showUsage = showUsage,
                            typing = typing,
                            isSpeaking = row.reply.id == speakingId,
                            canSpeak = canSpeak,
                            onRegenerate = { onRegenerate(row.reply) },
                            onContinue = onContinue,
                            onToggleSpeech = { onToggleSpeech(row.reply) },
                            onSend = onSend,
                            onApproval = onApproval,
                            avatarHandoff = avatarHandoff.takeIf { row.reply.id == handoffTargetId },
                            changes = changes[row.reply.id],
                            changesStyle = changesStyle,
                            onOpenChanges = onOpenChanges?.let { open -> { open(row.reply.id) } },
                        )
                        is ChatRow.Segment -> key(probeImmediate, probeSession) {
                            ReplySegmentContent(
                                row.reply,
                                row.segment,
                                showUsage = showUsage,
                                typing = typing,
                                isSpeaking = row.reply.id == speakingId,
                                canSpeak = canSpeak,
                                onRegenerate = { onRegenerate(row.reply) },
                                onContinue = onContinue,
                                onToggleSpeech = { onToggleSpeech(row.reply) },
                                onSend = onSend,
                                onApproval = onApproval,
                                avatarHandoff = avatarHandoff.takeIf {
                                    row.reply.id == handoffTargetId && row.segment is ReplySegment.Avatar
                                },
                                changes = changes[row.reply.id],
                                changesStyle = changesStyle,
                                onOpenChanges = onOpenChanges?.let { open -> { open(row.reply.id) } },
                                parseImmediately = probeImmediate,
                                probe = scrollProbe,
                                probeSlotId = probeSlotId,
                            )
                        }
                    }
                }
            }
        }
        }
        val clipboard = LocalClipboard.current
        Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp + topPadding),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    val next = !probeImmediate
                    probeImmediate = next
                    scrollProbe.reset(next)
                    probeSession = scrollProbe.session
                    probeCopied = false
                }) {
                    Text("IMM ${if (probeImmediate) "ON" else "OFF"}")
                }
                TextButton(onClick = { scrollProbe.mark(1) }) { Text("MARK") }
                TextButton(onClick = {
                    scrollProbe.reset(probeImmediate)
                    probeSession = scrollProbe.session
                    probeCopied = false
                }) { Text("RESET") }
                TextButton(onClick = {
                    scope.launch {
                        clipboard.copyText(scrollProbe.dump())
                        probeCopied = true
                    }
                }) { Text(if (probeCopied) "COPIED" else "COPY LOG") }
            }
        }
        ScrollToBottomButton(
            visible = !atBottom,
            onClick = { scope.launch { listState.animateScrollToItem(0) } },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = scrollButtonPadding + SCROLL_BUTTON_MARGIN),
        )
    }
}

@Composable
fun EmptyConversation(
    modifier: Modifier = Modifier,
    avatarSize: Dp = 96.dp,
    style: TextStyle = MaterialTheme.typography.displaySmallEmphasized,
    interactive: Boolean = false,
    typing: TypingAttention? = null,
    listeningLevel: Float? = null,
    knockout: KnockoutStage? = null,
    handoff: AvatarHandoff? = null,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        AgentAvatar(
            isWorking = false,
            size = avatarSize,
            modifier = handoff?.avatarModifier() ?: Modifier,
            interactive = interactive,
            typing = typing,
            listeningLevel = listeningLevel,
            knockout = knockout,
        )
        Text(
            rememberGreeting(),
            style = style,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = GREETING_MARGIN)
                .knockoutObstacle(knockout, GREETING_OBSTACLE)
                .graphicsLayer { alpha = handoff?.greetingAlpha ?: 1f },
        )
    }
}

private class VersionJump(val targetId: String, val offset: Int)

private fun LazyListState.versionJump(from: String, target: String): VersionJump? =
    layoutInfo.visibleItemsInfo.firstOrNull { it.key == from }?.let { VersionJump(target, it.offset) }

private fun DictationControls.listeningLevel(): Float? =
    (state as? DictationState.Recording)?.let { it.levels.lastOrNull() ?: 0f }

private const val FOCUS_FLASH_MS = 1_600
private val FOCUS_CORNER = 20.dp
private val SCROLL_BUTTON_MARGIN = 12.dp
private val COMPOSER_GAP = 8.dp

private const val GREETING_OBSTACLE = "greeting"
private val GREETING_MARGIN = 32.dp
private const val COMPOSER_OBSTACLE = "composer"

private val ComposerClearance = 104.dp
