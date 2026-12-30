package id.ai.aria.conversation

import id.ai.aria.ui.text.QuoteMarks
import android.util.Log
import id.ai.aria.data.attachments.Attachment
import id.ai.aria.data.attachments.AttachmentContent
import id.ai.aria.data.attachments.AttachmentStore
import id.ai.aria.data.chat.ChatRepository
import id.ai.aria.data.db.ChatEntity
import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.resolveMode
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import id.ai.aria.data.settings.AgentProfile
import id.ai.aria.data.settings.ChatMode
import id.ai.aria.data.settings.ModeProfile
import id.ai.aria.data.settings.profile
import id.ai.aria.data.settings.AppSettings
import id.ai.aria.data.settings.ProviderProfile
import id.ai.aria.data.settings.SettingsRepository
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ChatCompletionClient
import id.ai.aria.llm.ChatTurn
import id.ai.aria.llm.CompletionOptions
import id.ai.aria.llm.models.ModelFamily
import id.ai.aria.prompt.PromptLayer
import id.ai.aria.feature.chat.ContextMeter
import id.ai.aria.llm.models.ModelInfo
import id.ai.aria.llm.models.ModelOutput
import id.ai.aria.llm.models.ReasoningEffort
import id.ai.aria.data.models.ModelCatalog
import id.ai.aria.data.settings.ModelSelection
import id.ai.aria.llm.CompletionEvent
import id.ai.aria.llm.ProviderException
import id.ai.aria.llm.isOfficialOpenAi
import id.ai.aria.data.settings.ApiFormat
import id.ai.aria.llm.ReasoningBlock
import id.ai.aria.llm.STREAM_LOG_TAG
import id.ai.aria.llm.ReasoningTrace
import id.ai.aria.llm.ToolCall
import id.ai.aria.llm.ToolCallAccumulator
import id.ai.aria.llm.TokenUsage
import id.ai.aria.llm.ToolSpec
import id.ai.aria.llm.carriesReasoning
import id.ai.aria.llm.promptFingerprint
import id.ai.aria.llm.rejectsReplayedReasoning
import id.ai.aria.llm.withoutReasoning
import id.ai.aria.prompt.SystemPromptRenderer
import id.ai.aria.feature.mode.CODING_OPENED_TOOLS
import id.ai.aria.feature.mode.forMode
import id.ai.aria.feature.mode.modePromptBlock
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolRegistry
import id.ai.aria.tools.system.BackgroundCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import id.ai.aria.data.memory.MemoryStore
import id.ai.aria.skills.Skill
import id.ai.aria.skills.SkillStore
import id.ai.aria.tools.UseSkillTool

class ConversationRunner(
    private val chats: ChatRepository,
    private val settings: SettingsRepository,
    private val completions: ChatCompletionClient,
    private val systemPrompt: SystemPromptRenderer,
    private val tools: ToolRegistry,
    private val attachments: AttachmentStore,
    private val approvals: ToolApprovals,
    private val prompts: UserPrompts,
    private val catalog: ModelCatalog,
    private val generatedImages: GeneratedImages,
    private val memories: MemoryStore,
    private val skills: SkillStore,
    private val scope: CoroutineScope,
    private val gate: ToolGate = ToolGate.Open,
    private val openedTools: OpenedTools = OpenedTools(),
    private val incognito: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val jobs = ConcurrentHashMap<String, Job>()
    private val titler = ChatTitler(chats, completions, catalog)
    private val _drafts = MutableStateFlow<Map<String, StreamingDraft>>(emptyMap())
    private val queueLock = Any()
    private val _queues = MutableStateFlow<Map<String, List<QueuedMessage>>>(emptyMap())
    private val background = BackgroundCommands(scope)

    private val _compacting = MutableStateFlow<Set<String>>(emptySet())
    private val _compactFailures = MutableSharedFlow<CompactFailure>(extraBufferCapacity = 1)

    val drafts: StateFlow<Map<String, StreamingDraft>> = _drafts.asStateFlow()

    val compacting: StateFlow<Set<String>> = _compacting.asStateFlow()

    val compactFailures: SharedFlow<CompactFailure> = _compactFailures.asSharedFlow()

    val queues: StateFlow<Map<String, List<QueuedMessage>>> = _queues.asStateFlow()

    val activity: Flow<Map<String, ChatActivity>> = combine(_drafts, prompts.pending, background.running) { drafts, asked, backgrounded ->
        (drafts.keys + backgrounded).associateWith { chatId ->
            if (drafts[chatId]?.awaitingCallId != null || chatId in asked) ChatActivity.NEEDS_INPUT else ChatActivity.WORKING
        }
    }.distinctUntilChanged()

    init {
        scope.launch { chats.recoverInterruptedStreams() }
        scope.launch { background.finished.collect(::receiveBackgroundReport) }
    }

    private suspend fun receiveBackgroundReport(report: BackgroundCommands.Report) {
        if (chats.chat(report.chatId) != null) send(report.chatId, report.text, emptyList())
    }

    suspend fun startChat(
        text: String,
        attached: List<Attachment>,
        selection: ModelSelection? = null,
        agentId: String? = null,
        screenNote: String? = null,
        mode: ChatMode? = null,
    ): ChatEntity {
        val current = settings.current()
        val chosen = selection ?: current.activeSelection ?: throw NoModelConfiguredException()
        val chat = chats.createChat(titleFrom(text, attached), chosen, current.agent(agentId).id, mode)
        send(chat.id, text, attached, screenNote)
        return chat
    }

    suspend fun send(chatId: String, text: String, attached: List<Attachment>, screenNote: String? = null) {
        if (enqueueIfBusy(chatId, QueuedMessage(UUID.randomUUID().toString(), text.trim(), attached))) return
        chats.appendUserMessage(chatId, text.trim(), attached, systemPrompt.contextNote(withSkillNote(text, screenNote)))
        launchReply(chatId)
    }

    fun withdraw(chatId: String, messageId: String): QueuedMessage? = synchronized(queueLock) {
        val queued = _queues.value[chatId].orEmpty()
        val message = queued.firstOrNull { it.id == messageId } ?: return null
        setQueue(chatId, queued - message)
        message
    }

    private fun enqueueIfBusy(chatId: String, message: QueuedMessage): Boolean = synchronized(queueLock) {
        if (!jobs.containsKey(chatId)) return false
        setQueue(chatId, _queues.value[chatId].orEmpty() + message)
        true
    }

    private fun takeQueue(chatId: String, release: Job? = null): List<QueuedMessage> = synchronized(queueLock) {
        val queued = _queues.value[chatId].orEmpty()
        if (queued.isNotEmpty()) setQueue(chatId, emptyList()) else if (release != null) jobs.remove(chatId, release)
        queued
    }

    private fun hasQueued(chatId: String): Boolean = synchronized(queueLock) {
        !_queues.value[chatId].isNullOrEmpty()
    }

    /** Puts a just-taken batch back at the front, ahead of anything queued since. */
    private fun requeueFront(chatId: String, messages: List<QueuedMessage>) = synchronized(queueLock) {
        setQueue(chatId, messages + _queues.value[chatId].orEmpty())
    }

    private fun setQueue(chatId: String, messages: List<QueuedMessage>) =
        _queues.update { if (messages.isEmpty()) it - chatId else it + (chatId to messages) }

    private suspend fun appendQueued(chatId: String, queued: List<QueuedMessage>) =
        queued.forEach { chats.appendUserMessage(chatId, it.text, it.attachments, systemPrompt.contextNote(withSkillNote(it.text, null))) }

    private fun deliverQueuedLater(chatId: String, queued: List<QueuedMessage>) {
        if (queued.isEmpty()) return
        scope.launch {
            appendQueued(chatId, queued)
            launchReply(chatId)
        }
    }

    private suspend fun withSkillNote(text: String, screenNote: String?): String? {
        val invoked = skills.invoked(text)?.takeIf { tools.permission(UseSkillTool.NAME, settings.current().tools) != ToolPermission.OFF }
        val note = invoked?.let { "The user invoked the skill \"${it.name}\" with a slash command. Call use_skill with this name first and follow its instructions." }
        return listOfNotNull(screenNote, note).joinToString("\n").ifEmpty { null }
    }

    suspend fun edit(chatId: String, messageId: String, text: String, added: List<Attachment>) {
        chats.editUserMessage(messageId, text, added) ?: return
        launchReply(chatId)
    }

    suspend fun regenerate(assistantMessage: MessageEntity) {
        cancel(assistantMessage.chatId)
        val history = chats.history(assistantMessage.chatId)
        val prompt = history.lastOrNull { it.role == MessageRole.USER && it.createdAt < assistantMessage.createdAt } ?: return
        chats.truncateAfter(prompt)
        launchReply(assistantMessage.chatId)
    }

    fun continueReply(chatId: String) = launchReply(chatId, resuming = true)

    fun compact(chatId: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) { runCompaction(chatId) }
        if (jobs.putIfAbsent(chatId, job) != null) return job.cancel()
        job.invokeOnCompletion { jobs.remove(chatId, job) }
        job.start()
    }

    private suspend fun runCompaction(chatId: String) {
        val self = currentCoroutineContext()[Job]
        try {
            compactNow(chatId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _compactFailures.tryEmit(CompactFailure(chatId, sanitizedCompactFailureReason(e)))
        } finally {
            deliverQueuedLater(chatId, takeQueue(chatId, release = self))
        }
    }

    /** Runs one compaction and keeps [compacting] up to date; failures propagate to the caller. */
    private suspend fun compactNow(chatId: String) {
        _compacting.update { it + chatId }
        try {
            summarize(chatId)
        } finally {
            _compacting.update { it - chatId }
        }
    }

    /**
     * Automatic compaction before a reply and at round boundaries inside a run: when the
     * chat's projected context use (last reported use plus rows appended since, e.g. tool
     * results) reaches the effective auto-compact threshold (the Coding profile's in a
     * Coding chat, otherwise the global setting) or [ContextCompaction.AUTO_COMPACT_AT] of
     * its limit, whichever first. [gate] carries the run's anti-loop state and [budgetSpent]
     * blocks compaction once the run budget is spent. Best effort throughout — a failure
     * anywhere here (settings/history/model resolution included) leaves the run to continue
     * on the uncompacted history; only cancellation propagates. A failed summary is not
     * retried this run, while a preamble failure made no model call and does not latch the
     * gate. Compaction usage itself stays outside the run budget.
     */
    private suspend fun maybeAutoCompact(chatId: String, run: ModeRun, gate: AutoCompactRunGate, budgetSpent: Boolean) {
        try {
            if (incognito) return
            val current = settings.current()
            val threshold = if (run.mode == ChatMode.CODING) run.profile.autoCompactThreshold else current.chat.autoCompactThreshold
            if (threshold == null) return
            if (chatId in _compacting.value) return
            val model = resolveModel(chatId, current) ?: return
            val info = catalog.infoLoaded(model.provider.id, model.modelId)
            val selection = ModelSelection(model.provider.id, model.modelId, model.reasoningEffort)
            val limit = ContextMeter.limitFor(current.chat.contextWindow(selection) ?: info.contextLength)
            val used = ContextMeter.projectedUsedBy(chats.history(chatId))
            if (!gate.decide(used, limit, threshold, budgetSpent)) return
            try {
                compactNow(chatId)
                gate.onCompacted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                gate.onFailed()
                // Class name only: provider error text can echo request details.
                Log.i(STREAM_LOG_TAG, "auto compact failed for $chatId: ${e.javaClass.simpleName}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(STREAM_LOG_TAG, "auto compact check failed for $chatId: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun summarize(chatId: String) {
        val current = settings.current()
        val model = resolveModel(chatId, current) ?: throw IllegalStateException(NO_MODEL_SELECTED)
        val chat = chats.chat(chatId)
        val agent = current.agents.forChat(chat?.agentId)
        val run = modeRun(chat, agent, current)
        openCodingTools(chatId, run)
        // MCP tool names only exist once their server is Ready; the mode adjustment must
        // see them, or a Daily run would leak MCP tools into the catalog and search.
        tools.awaitReady()
        val toolSettings = runToolSettings(agent, current, run)
        val fullHistory = chats.history(chatId)
        val history = Compaction.effective(fullHistory)
        check(history.any { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }) { "Nothing to compact yet" }
        // With a helper model set, compaction tries it first and only falls back on
        // helper-specific failures; without one the chat model runs alone as before.
        val auxiliary = current.chat.auxiliaryModel?.let { selection ->
            suspend {
                val provider = current.provider(selection.providerId)
                    ?: throw ProviderException.InvalidConfiguration("The auxiliary model's provider no longer exists")
                summaryWith(ResolvedModel(provider, selection.modelId, selection.reasoningEffort), chatId, agent, toolSettings, run, history)
            }
        }
        val summary = withAuxiliaryFallback(
            auxiliary = auxiliary,
            main = { summaryWith(model, chatId, agent, toolSettings, run, history) },
            deterministic = {
                val text = deterministicSummary(chat?.title, fullHistory)
                Summary(text, LOCAL_SUMMARY_MODEL, TokenUsage(0, text.length / CHARS_PER_TOKEN))
            },
        )
        chats.appendCompaction(chatId, summary.modelId, summary.text, summary.usage)
    }

    /** One summarization attempt with [model], shaped by that model's own family and traits. */
    private suspend fun summaryWith(
        model: ResolvedModel,
        chatId: String,
        agent: AgentProfile,
        toolSettings: ToolSettings,
        run: ModeRun,
        history: List<MessageEntity>,
    ): Summary {
        val info = catalog.infoLoaded(model.provider.id, model.modelId)
        if (info.traits.output == ModelOutput.IMAGE) {
            throw ProviderException.InvalidConfiguration("Image models cannot summarize chats")
        }
        val turns = buildTurns(chatId, agent, toolSettings, run, history, continuing = "", family = info.family, toolsAvailable = toolsAvailable(info)) + ChatTurn(ChatTurn.Role.USER, Compaction.INSTRUCTION)
        val options = CompletionOptions(
            reasoningEffort = null,
            reasoningControl = info.traits.reasoningControl,
            output = info.traits.output,
            explicitCaching = info.family == ModelFamily.CLAUDE,
            nativeImageTool = false,
        )
        val summary = StringBuilder()
        var usage: TokenUsage? = null
        streamResilient(model, turns, toolSpecsFor(info, toolSettings, chatId), options).collect { event ->
            when (event) {
                is CompletionEvent.ContentDelta -> summary.append(event.text)
                is CompletionEvent.Usage -> usage = event.usage.pricedWith(info.pricing)
                else -> Unit
            }
        }
        val text = summary.toString().trim()
        if (text.isEmpty()) throw EmptyModelOutputException()
        return Summary(text, model.modelId, usage ?: estimatedUsage(turns, text))
    }

    private fun estimatedUsage(turns: List<ChatTurn>, summary: String) =
        TokenUsage(turns.sumOf { it.content.length } / CHARS_PER_TOKEN, summary.length / CHARS_PER_TOKEN)

    fun cancel(chatId: String) {
        takeQueue(chatId)
        jobs.remove(chatId)?.cancel()
    }

    fun interrupt(chatId: String) {
        val queued = takeQueue(chatId)
        jobs.remove(chatId)?.cancel()
        deliverQueuedLater(chatId, queued)
    }

    suspend fun cancelAndWait(chatId: String) {
        takeQueue(chatId)
        jobs.remove(chatId)?.cancelAndJoin()
    }

    fun cancelAll() {
        jobs.keys.toList().forEach(::cancel)
    }

    private fun launchReply(chatId: String, resuming: Boolean = false) {
        cancel(chatId)
        val job = scope.launch(start = CoroutineStart.LAZY) { generateReply(chatId, resuming) }
        jobs[chatId] = job
        job.invokeOnCompletion { jobs.remove(chatId, job) }
        job.start()
    }

    private suspend fun generateReply(chatId: String, resuming: Boolean) {
        val current = settings.current()
        val model = resolveModel(chatId, current) ?: return chats.save(errorMessage(chatId, NO_MODEL_SELECTED))
        val chat = chats.chat(chatId)
        val agent = current.agents.forChat(chat?.agentId)
        val run = modeRun(chat, agent, current)
        openCodingTools(chatId, run)
        val self = currentCoroutineContext()[Job]
        val budget = current.chat.runBudgetTokens
        try {
            // A zero budget stops before the first model call (auto-compact included).
            if (budget != null && shouldStopForBudget(0, budget)) return saveBudgetClosing(chatId, model, spent = 0, budget)
            var spent = 0
            var failedRound = if (resuming) chats.history(chatId).lastOrNull()?.takeIf(::isFailedRound) else null
            var failures = 0
            val autoCompactGate = AutoCompactRunGate()
            maybeAutoCompact(chatId, run, autoCompactGate, budgetSpent = shouldStopForBudget(spent, budget))
            while (true) {
                // MCP tool names only exist once their server is Ready; recompute the mode
                // adjustment after waiting, or a Daily run leaks MCP into catalog and search
                // (including a server that only became Ready mid-run).
                tools.awaitReady()
                val toolSettings = runToolSettings(agent, current, run)
                when (val outcome = streamRound(chatId, model, agent, toolSettings, run, failedRound)) {
                    is RoundOutcome.Failed -> {
                        spent += runSpentTokens(outcome.draft.usage)
                        val plan = retryPlan(outcome.failure, ++failures) ?: return
                        // A retry is another model call, so the budget gates it too.
                        if (budget != null && shouldStopForBudget(spent, budget)) return saveBudgetClosing(chatId, model, spent, budget)
                        failedRound = outcome.row
                        // No boundary compaction before a retry: it replays the same round
                        // (resumed row plus its partial text), so compacting here would fold
                        // that partial into a summary and then replay it. The next finished
                        // round's boundary checks again.
                        waitBeforeRetry(chatId, outcome, failures, plan)
                    }
                    is RoundOutcome.Finished -> {
                        spent += runSpentTokens(outcome.draft.usage)
                        failures = 0
                        failedRound = null
                        val answered = outcome.draft.toolCalls.isEmpty()
                        // Recomputed per tool call: a server that became Ready after the
                        // await timeout, during streaming, must still be hidden in Daily.
                        val endsTurn = !answered && runTools(chatId, outcome.draft, { runToolSettings(agent, current, run) }, run)
                        val finishing = answered || endsTurn
                        // Budget spent: no further model call in this run. Mid tool-chain the
                        // completed tool results are already saved above, so a closing message
                        // ends the run cleanly; a finished answer needs none. Queued messages
                        // stay queued and start a fresh run (fresh budget) from the finally.
                        if (budget != null && shouldStopForBudget(spent, budget)) {
                            if (!finishing) saveBudgetClosing(chatId, model, spent, budget)
                            else if (answered) labelLater(chatId, model, current)
                            return
                        }
                        // Round boundary: tool results are saved and another model call may
                        // follow, so check the auto-compact threshold against the latest
                        // projected use before it. The queue is only taken after any
                        // compaction: holding a taken batch across that long await would
                        // lose it to an interrupt/cancel in between and block withdraw,
                        // while leaving it queued keeps both working and lets messages
                        // arriving during compaction join verbatim after the summary
                        // instead of being folded into it. The budget check above already
                        // returned when spent; passing it keeps that invariant in the gate.
                        if (finishing && !hasQueued(chatId)) {
                            // Nothing queued: drain-and-release atomically (Task 10 race).
                            // A message racing in returns non-empty instead; put it back
                            // so the compaction below does not hold it in a local.
                            val raced = takeQueue(chatId, release = self)
                            if (raced.isEmpty()) {
                                if (answered) labelLater(chatId, model, current)
                                return
                            }
                            requeueFront(chatId, raced)
                        }
                        maybeAutoCompact(chatId, run, autoCompactGate, budgetSpent = shouldStopForBudget(spent, budget))
                        // Re-decide continuation from the post-compaction queue: everything
                        // may have been withdrawn during compaction, in which case a
                        // finishing run ends here with the same atomic release.
                        val queued = takeQueue(chatId, release = self.takeIf { finishing })
                        if (finishing && queued.isEmpty()) {
                            if (answered) labelLater(chatId, model, current)
                            return
                        }
                        appendQueued(chatId, queued)
                    }
                }
            }
        } finally {
            _drafts.update { drafts -> if (jobs[chatId].let { it == null || it === self }) drafts - chatId else drafts }
            deliverQueuedLater(chatId, takeQueue(chatId, release = self))
        }
    }

    private fun isFailedRound(message: MessageEntity) = message.role == MessageRole.ASSISTANT && message.status == MessageStatus.ERROR

    private suspend fun retryPlan(failure: Exception, attempt: Int): ReplyRetry.Plan? =
        ReplyRetry.plan(failure, attempt)?.takeIf { settings.current().chat.autoRetry }

    private suspend fun waitBeforeRetry(chatId: String, failed: RoundOutcome.Failed, attempt: Int, plan: ReplyRetry.Plan) {
        publish(chatId, failed.draft.copy(retry = RetryWait(attempt, plan.limit, clock() + plan.delayMs, failed.error)))
        delay(plan.delayMs)
    }

    private fun labelLater(chatId: String, model: ResolvedModel, current: AppSettings) {
        if (!incognito && current.chat.autoTitle) scope.launch { titler.labelIfNeeded(chatId, model, auxiliaryModel(current)) }
    }

    /** The configured helper model, or null when unset or its provider is gone (titles then use the chat model). */
    private fun auxiliaryModel(current: AppSettings): ResolvedModel? =
        current.chat.auxiliaryModel?.let { selection ->
            current.provider(selection.providerId)?.let { ResolvedModel(it, selection.modelId, selection.reasoningEffort) }
        }

    private suspend fun streamRound(
        chatId: String,
        model: ResolvedModel,
        agent: AgentProfile,
        toolSettings: ToolSettings,
        run: ModeRun,
        resumed: MessageEntity?,
    ): RoundOutcome {
        // The caller awaited tool readiness and recomputed the mode adjustment for this round.
        val info = catalog.infoLoaded(model.provider.id, model.modelId)
        val traits = info.traits
        val options = CompletionOptions(
            reasoningEffort = model.reasoningEffort?.takeIf { traits.reasoning },
            reasoningControl = traits.reasoningControl,
            output = traits.output,
            explicitCaching = info.family == ModelFamily.CLAUDE,
            nativeImageTool = model.provider.format == ApiFormat.OPENAI_RESPONSES && model.provider.isOfficialOpenAi,
        )
        val toolSpecs = toolSpecsFor(info, toolSettings, chatId)
        val message = resumed?.let { chats.reopen(it, model.modelId) } ?: chats.startAssistantMessage(chatId, model.modelId)
        val written = resumed?.content.orEmpty()
        val turns = buildTurns(chatId, agent, toolSettings, run, chats.history(chatId).filterNot { it.id == message.id }, continuing = written, family = info.family, toolsAvailable = toolsAvailable(info))
        val prompt = promptFingerprint(turns, toolSpecs)
        val accumulator = ToolCallAccumulator()
        var draft = StreamingDraft(message.id, content = written, reasoning = "", toolCalls = emptyList(), runningCallIds = emptySet(), awaitingCallId = null, usage = null)
        publish(chatId, draft)
        try {
            streamResilient(model, turns, toolSpecs, options).collect { event ->
                draft = when (event) {
                    is CompletionEvent.ContentDelta -> draft.copy(content = draft.content + event.text)
                    is CompletionEvent.ReasoningDelta -> draft.copy(reasoning = draft.reasoning + event.text)
                    is CompletionEvent.ReasoningBlockDone -> draft.copy(reasoningBlocks = draft.reasoningBlocks + event.block)
                    is CompletionEvent.ImageOutput -> draft.copy(images = draft.images + event.url)
                    is CompletionEvent.ToolCallDelta -> draft.copy(toolCalls = accumulator.apply { add(event) }.calls())
                    is CompletionEvent.Finished -> draft
                    is CompletionEvent.Usage -> draft.copy(usage = event.usage.pricedWith(info.pricing))
                }
                publish(chatId, draft)
            }
            persist(message, draft, MessageStatus.COMPLETE, errorText = null, trace = reasoningTrace(model, prompt, draft))
            return RoundOutcome.Finished(draft)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { persist(message, draft, MessageStatus.CANCELLED, errorText = null, trace = reasoningTrace(model, prompt, draft)) }
            throw e
        } catch (e: Exception) {
            val error = ReplyErrors.encode(e)
            return RoundOutcome.Failed(draft, persist(message, draft, MessageStatus.ERROR, errorText = error, trace = null), e, error)
        }
    }

    suspend fun previewPrompt(chatId: String): PromptPreview? {
        val current = settings.current()
        val model = resolveModel(chatId, current) ?: return null
        val chat = chats.chat(chatId)
        val agent = current.agents.forChat(chat?.agentId)
        val run = modeRun(chat, agent, current)
        openCodingTools(chatId, run)
        tools.awaitReady()
        val toolSettings = runToolSettings(agent, current, run)
        val info = catalog.infoLoaded(model.provider.id, model.modelId)
        return PromptPreview(buildTurns(chatId, agent, toolSettings, run, chats.history(chatId), continuing = "", family = info.family, toolsAvailable = toolsAvailable(info)), toolSpecsFor(info, toolSettings, chatId))
    }

    /** The mode one run of [chat] works in: the chat's choice, else its agent's, else the global default. */
    private fun modeRun(chat: ChatEntity?, agent: AgentProfile, current: AppSettings): ModeRun =
        ModeRun(resolveMode(chat, agent, current.mode.effectiveDefaultMode), chat?.projectPath)

    private fun runToolSettings(agent: AgentProfile, current: AppSettings, run: ModeRun): ToolSettings =
        agent.tools(current.tools).forMode(run.mode, current.mode, tools.all.map { it.spec.name })

    /** A Coding chat starts with its shell helpers already opened, not behind search_tools. */
    private fun openCodingTools(chatId: String, run: ModeRun) {
        if (run.mode == ChatMode.CODING) openedTools.open(chatId, CODING_OPENED_TOOLS)
    }

    private fun toolsAvailable(info: ModelInfo): Boolean =
        info.traits.output != ModelOutput.IMAGE && info.toolUse != false

    private fun toolSpecsFor(info: ModelInfo, toolSettings: ToolSettings, chatId: String): List<ToolSpec> =
        if (!toolsAvailable(info)) emptyList() else tools.specs(toolSettings, openedTools.opened(chatId))

    /**
     * Runs the round's tool calls. [toolSettings] is recomputed for every call against the
     * live registry, so tools that only became visible after the round started (an MCP server
     * finishing loading past the await timeout) still get the mode's visibility applied —
     * including once more after approval and the lock gate, which suspend and can let a
     * server finish loading in between.
     */
    private suspend fun runTools(chatId: String, round: StreamingDraft, toolSettings: () -> ToolSettings, run: ModeRun): Boolean {
        for (call in round.toolCalls) {
            val settings = toolSettings()
            // An unopened deferred tool is rejected by the registry; do not ask approval
            // or apply the lock gate for a call that will not run.
            val unopened = tools.isUnopenedDeferred(call.name, settings, openedTools.opened(chatId))
            val outcome = if (unopened || isApproved(chatId, round, call, settings)) {
                publish(chatId, round.copy(runningCallIds = setOf(call.id)))
                if (unopened || gate.admit(call.name)) {
                    val context = ToolContext(
                        chatId = chatId,
                        commands = background,
                        callId = call.id.takeUnless { incognito },
                        readPathMaxChars = run.profile.readPathMaxChars,
                        projectPath = run.projectPath.takeIf { run.mode == ChatMode.CODING },
                    )
                    // Last recompute, with no suspension between it and the registry's
                    // permission/search check inside run: approval and the gate above can
                    // take long enough for an MCP server to become Ready, and the settings
                    // from before them would not name its tools to hide them in Daily.
                    tools.run(call, toolSettings(), context, openedTools.opened(chatId), run.profile.toolResultMaxChars)
                } else {
                    ToolOutcome.error(LOCKED_REFUSAL)
                }
            } else {
                ToolOutcome.denied()
            }
            openedTools.onToolOutcome(chatId, call.name, outcome)
            chats.appendToolResult(chatId, call.id, outcome.content, outcome.messageStatus, outcome.attachments)
        }
        return round.toolCalls.all(tools::endsTurn)
    }

    private suspend fun isApproved(chatId: String, round: StreamingDraft, call: ToolCall, settings: ToolSettings): Boolean {
        // Per-call permission: run_command can ask in one environment and run freely in
        // another, and a session approval is remembered per environment too.
        val sessionKey = tools.approvalKey(call, settings)
        if (tools.permission(call, settings) != ToolPermission.ASK || approvals.isAllowedForSession(chatId, sessionKey)) return true
        publish(chatId, round.copy(awaitingCallId = call.id))
        return approvals.request(chatId, call, sessionKey)
    }

    private suspend fun buildTurns(chatId: String, agent: AgentProfile, toolSettings: ToolSettings, run: ModeRun, fullHistory: List<MessageEntity>, continuing: String, family: ModelFamily?, toolsAvailable: Boolean): List<ChatTurn> {
        val history = ContextDiet.diet(Compaction.effective(fullHistory))
        val contents = mutableMapOf<String, AttachmentContent>()
        history.flatMap { Attachment.decode(it.attachmentsJson) }.forEach { attachment ->
            attachments.contentFor(attachment)?.let { contents[attachment.id] = it }
        }
        val opened = openedTools.opened(chatId)
        return TurnAssembler.assemble(systemPrompt.render(
                agent,
                tools.promptNotes(toolSettings, opened),
                if (gate.privateContextAllowed()) memories.instant() else emptyList(),
                activeSkills(toolSettings),
                layer = PromptLayer.text(family),
                deferredToolsBlock = if (toolsAvailable) deferredCatalogBlock(tools.deferredCatalog(toolSettings, opened)) else null,
                modeBlock = modePromptBlock(run.mode, run.projectPath),
            ), history, contents, continuing)
    }

    private fun activeSkills(toolSettings: ToolSettings): List<Skill> =
        if (tools.permission(UseSkillTool.NAME, toolSettings) == ToolPermission.OFF) emptyList() else skills.enabled()

    private suspend fun resolveModel(chatId: String, current: AppSettings): ResolvedModel? {
        val chat = chats.chat(chatId)
        val chatProvider = current.provider(chat?.providerId)
        if (chatProvider != null && !chat?.modelId.isNullOrBlank()) {
            return ResolvedModel(chatProvider, chat.modelId, chat.reasoningEffort?.let(ReasoningEffort::fromWire))
        }
        val active = current.activeSelection ?: return null
        val provider = current.provider(active.providerId) ?: return null
        return ResolvedModel(provider, active.modelId, active.reasoningEffort)
    }

    private fun streamResilient(model: ResolvedModel, turns: List<ChatTurn>, toolSpecs: List<ToolSpec>, options: CompletionOptions): Flow<CompletionEvent> =
        streamWithReplayFallback(model, turns, toolSpecs, options).retryWhileSilent(onRetry = ::logRetry)

    private fun logRetry(attempt: Int, failure: ProviderException.Network, delayMs: Long) {
        Log.i(STREAM_LOG_TAG, "nothing received yet, retry $attempt in $delayMs ms after ${failure.kind}")
    }

    private fun streamWithReplayFallback(model: ResolvedModel, turns: List<ChatTurn>, toolSpecs: List<ToolSpec>, options: CompletionOptions): Flow<CompletionEvent> =
        completions.stream(model.provider, model.modelId, turns, toolSpecs, options).catch { failure ->
            if (failure !is ProviderException.Http || !failure.rejectsReplayedReasoning() || !turns.carriesReasoning()) throw failure
            emitAll(completions.stream(model.provider, model.modelId, turns.withoutReasoning(), toolSpecs, options))
        }

    private fun reasoningTrace(model: ResolvedModel, prompt: String, draft: StreamingDraft): ReasoningTrace? =
        draft.reasoningBlocks.takeIf { it.isNotEmpty() }?.let { ReasoningTrace(model.provider.format, model.modelId, prompt, it) }

    private suspend fun persist(message: MessageEntity, draft: StreamingDraft, status: MessageStatus, errorText: String?, trace: ReasoningTrace?): MessageEntity {
        val images = if (draft.images.isEmpty()) emptyList() else generatedImages.store(draft.images)
        val saved = message.copy(
            attachmentsJson = Attachment.encode(images),
            content = draft.content,
            reasoning = draft.reasoning.ifEmpty { null },
            reasoningTraceJson = trace?.let(TurnAssembler::encodeTrace),
            status = status,
            errorText = errorText,
            toolCallsJson = TurnAssembler.encodeToolCalls(draft.toolCalls),
            finishedAt = clock(),
            promptTokens = draft.usage?.promptTokens,
            completionTokens = draft.usage?.completionTokens,
            cachedTokens = draft.usage?.cachedTokens?.takeIf { it > 0 },
            costUsd = draft.usage?.costUsd,
        )
        chats.save(saved)
        return saved
    }

    /** The run's closing message when its token budget is spent; a normal reply, not an error. */
    private suspend fun saveBudgetClosing(chatId: String, model: ResolvedModel, spent: Int, budget: Int) {
        val row = chats.startAssistantMessage(chatId, model.modelId)
        chats.save(
            row.copy(
                content = "Stopped here: this run reached its token budget ($spent of $budget tokens used). " +
                    "Send another message to continue.",
                status = MessageStatus.COMPLETE,
                finishedAt = clock(),
            ),
        )
    }

    private suspend fun errorMessage(chatId: String, text: String): MessageEntity =
        chats.startAssistantMessage(chatId, modelId = "").copy(status = MessageStatus.ERROR, errorText = text)

    private fun publish(chatId: String, draft: StreamingDraft) = _drafts.update { it + (chatId to draft) }

    private fun titleFrom(text: String, attached: List<Attachment>): String {
        val singleLine = QuoteMarks.plain(text).trim().replace(WHITESPACE, " ").ifEmpty { attached.firstOrNull()?.name.orEmpty() }
        return if (singleLine.length <= TITLE_MAX_CHARS) singleLine else singleLine.take(TITLE_MAX_CHARS).trimEnd() + "…"
    }

    private companion object {
        const val TITLE_MAX_CHARS = 48
        const val CHARS_PER_TOKEN = 4
        const val LOCAL_SUMMARY_MODEL = "local"
        const val NO_MODEL_SELECTED = "No model selected. Add a provider in settings."
        const val LOCKED_REFUSAL = "The phone is locked and the user did not confirm it, so this tool did not run. Do not retry it; tell the user to unlock the phone or confirm when asked, then try again."
        val WHITESPACE = Regex("""\s+""")
    }
}

private val ToolOutcome.messageStatus: MessageStatus
    get() = when {
        isDenied -> MessageStatus.CANCELLED
        isError -> MessageStatus.ERROR
        else -> MessageStatus.COMPLETE
    }

enum class ChatActivity { WORKING, NEEDS_INPUT }

class CompactFailure(val chatId: String, val reason: String)

data class QueuedMessage(val id: String, val text: String, val attachments: List<Attachment>)

data class StreamingDraft(
    val messageId: String,
    val content: String,
    val reasoning: String,
    val toolCalls: List<ToolCall>,
    val runningCallIds: Set<String>,
    val awaitingCallId: String?,
    val usage: TokenUsage?,
    val images: List<String> = emptyList(),
    val reasoningBlocks: List<ReasoningBlock> = emptyList(),
    val retry: RetryWait? = null,
)

data class RetryWait(val attempt: Int, val limit: Int, val resumesAt: Long, val error: String)

/** One run's resolved mode and everything the profile applies to that run. */
private data class ModeRun(val mode: ChatMode, val projectPath: String?) {
    val profile: ModeProfile = mode.profile()
}

private sealed interface RoundOutcome {
    class Finished(val draft: StreamingDraft) : RoundOutcome

    class Failed(val draft: StreamingDraft, val row: MessageEntity, val failure: Exception, val error: String) : RoundOutcome
}

data class PromptPreview(val turns: List<ChatTurn>, val tools: List<ToolSpec>)

data class ResolvedModel(val provider: ProviderProfile, val modelId: String, val reasoningEffort: ReasoningEffort?)

/** One compaction summary and the model (or "local") that produced it. */
private data class Summary(val text: String, val modelId: String, val usage: TokenUsage)

class NoModelConfiguredException : IllegalStateException("Add a provider and choose a model in settings first")
