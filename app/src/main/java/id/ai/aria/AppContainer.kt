package id.ai.aria

import android.content.Context
import id.ai.aria.data.backup.BackupManager
import id.ai.aria.data.files.ChatSentFiles
import id.ai.aria.data.files.FileLibrary
import id.ai.aria.data.files.RemovalFallback
import id.ai.aria.data.chat.SearchHistory
import id.ai.aria.ui.haptics.HapticEngine
import id.ai.aria.assistant.AssistantPresence
import id.ai.aria.assistant.ScreenContextStore
import id.ai.aria.conversation.BackgroundWorkService
import id.ai.aria.conversation.ChatSpace
import id.ai.aria.conversation.ConversationRunner
import id.ai.aria.data.changes.ChangeRollback
import id.ai.aria.data.changes.FileHistory
import id.ai.aria.data.changes.FileSnapshots
import id.ai.aria.data.changes.RevisionBlobs
import id.ai.aria.system.lifecycle.AppVisibility
import id.ai.aria.conversation.GeneratedImages
import id.ai.aria.conversation.OpenedTools
import id.ai.aria.conversation.UserPrompts
import id.ai.aria.tools.TodoWriteTool
import id.ai.aria.tools.ToolOutputOverflow
import id.ai.aria.tools.files.EditFileTool
import id.ai.aria.tools.AskUserTool
import id.ai.aria.data.models.ModelCatalog
import id.ai.aria.conversation.ToolApprovals
import id.ai.aria.data.attachments.AttachmentStore
import id.ai.aria.data.chat.ChatDrafts
import id.ai.aria.tools.chats.ExportChatTool
import id.ai.aria.tools.chats.ListChatsTool
import id.ai.aria.tools.chats.ReadChatTool
import id.ai.aria.tools.chats.SearchMessagesTool
import id.ai.aria.data.updates.UpdateChecker
import id.ai.aria.data.updates.UpdateDownloader
import id.ai.aria.data.chat.ChatRepository
import id.ai.aria.data.db.AppDatabase
import id.ai.aria.data.memory.MemoryStore
import id.ai.aria.llm.EmbeddingClient
import id.ai.aria.tools.memory.MemoryDeleteTool
import id.ai.aria.tools.memory.MemorySaveTool
import id.ai.aria.tools.memory.MemorySearchTool
import id.ai.aria.tools.memory.MemoryUpdateTool
import id.ai.aria.data.settings.AssistantSettings
import id.ai.aria.data.settings.ImageQuality
import id.ai.aria.feature.mode.ModeController
import id.ai.aria.data.settings.LockGuard
import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.SecretCipher
import id.ai.aria.data.settings.SettingsRepository
import id.ai.aria.llm.ChatCompletionClient
import id.ai.aria.llm.ToolCall
import id.ai.aria.mcp.McpToolbox
import id.ai.aria.mcp.auth.McpOAuth
import id.ai.aria.mcp.auth.McpSignIn
import id.ai.aria.data.settings.McpOAuthSession
import id.ai.aria.llm.ModelCatalogClient
import id.ai.aria.llm.auth.ChatGptAuthClient
import id.ai.aria.llm.auth.ChatGptTokenAuthorizer
import id.ai.aria.llm.TranscriptionClient
import id.ai.aria.llm.VoiceListClient
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.prompt.DeviceInfoProvider
import id.ai.aria.prompt.SystemPromptRenderer
import id.ai.aria.tools.ReadScreenTool
import id.ai.aria.tools.SearchToolsTool
import id.ai.aria.system.control.PhoneControl
import id.ai.aria.system.control.PhoneUseSounds
import id.ai.aria.tools.phone.PhoneActionTool
import id.ai.aria.tools.phone.PhoneScreenTool
import id.ai.aria.system.lock.DeviceLock
import id.ai.aria.tools.phone.PhoneHandoffTool
import id.ai.aria.tools.phone.PhoneScreenshotTool
import id.ai.aria.tools.ShowChartTool
import id.ai.aria.tools.ShowDiagramTool
import id.ai.aria.tools.ShowUiTool
import id.ai.aria.tools.UseSkillTool
import id.ai.aria.skills.SkillInstaller
import id.ai.aria.skills.SkillSearchClient
import id.ai.aria.skills.SkillStore
import id.ai.aria.tools.system.RunCommandTool
import id.ai.aria.tools.system.StopCommandTool
import id.ai.aria.tools.system.RunPythonTool
import id.ai.aria.system.health.DeviceHealth
import id.ai.aria.system.health.NetworkWatch
import id.ai.aria.system.health.WorkKeepAlive
import id.ai.aria.system.shell.AccessStatus
import id.ai.aria.system.shell.ShellAccess
import id.ai.aria.tools.ToolRegistry
import id.ai.aria.data.reminders.ReminderRepository
import id.ai.aria.system.reminders.ClockApp
import id.ai.aria.system.reminders.ReminderAlarms
import id.ai.aria.tools.reminders.CancelReminderTool
import id.ai.aria.tools.reminders.ListRemindersTool
import id.ai.aria.tools.reminders.SetAlarmTool
import id.ai.aria.tools.reminders.SetReminderTool
import id.ai.aria.tools.reminders.SetTimerTool
import id.ai.aria.system.files.DeviceFiles
import id.ai.aria.system.files.ShellRemoval
import id.ai.aria.system.python.PythonRuntime
import id.ai.aria.tools.files.ReadPathTool
import id.ai.aria.tools.files.SendFilesTool
import id.ai.aria.tools.files.WriteFileTool
import id.ai.aria.tools.weather.WeatherTool
import id.ai.aria.tools.web.PageFetcher
import id.ai.aria.tools.web.ReadWebpageTool
import id.ai.aria.tools.web.WebSearchTool
import id.ai.aria.tools.web.WebSearcher
import id.ai.aria.data.settings.AgentProfile
import id.ai.aria.data.settings.VoiceSettings
import id.ai.aria.data.media.InlineMedia
import id.ai.aria.voice.ProviderSpeechSynthesizer
import id.ai.aria.voice.SpeechSynthesizer
import id.ai.aria.voice.SystemSpeechSynthesizer
import id.ai.aria.voice.VoicePreviewPlayer
import id.ai.aria.voice.VoiceRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val visibility = AppVisibility()
    val assistant = AssistantPresence()

    val settings = SettingsRepository(context, SecretCipher(), applicationScope)
    val mode = ModeController(settings)
    val assistantSettings: StateFlow<AssistantSettings?> = settings.settings.map { it.assistant }.distinctUntilChanged()
        .stateIn(applicationScope, SharingStarted.Eagerly, null)
    val hapticEngine = HapticEngine(appContext)
    val httpClients = HttpClientProvider(settings.networkSettings, applicationScope)

    private val database = AppDatabase.build(context)
    private val imageQuality: suspend () -> ImageQuality = { settings.settings.first().chat.imageQuality }
    val attachments = AttachmentStore(context, imageQuality = imageQuality)
    val chats = ChatRepository(database.chatDao(), database.messageDao(), database.folderDao(), attachments, ChatDrafts(appContext), forgetChanges = { fileHistory.forget(it) })
    private val incognitoDirectory = File(appContext.cacheDir, INCOGNITO_DIR)
    private val incognitoDatabase = AppDatabase.buildInMemory(context)
    private val incognitoAttachments = AttachmentStore(appContext, incognitoDirectory, imageQuality)
    private val incognitoChats = ChatRepository(
        incognitoDatabase.chatDao(), incognitoDatabase.messageDao(), incognitoDatabase.folderDao(), incognitoAttachments, ChatDrafts(appContext, persisted = false),
    )
    val searchHistory = SearchHistory(appContext)
    val reminders = ReminderRepository(database.reminderDao(), ReminderAlarms(appContext))
    val memories = MemoryStore(database.memoryDao(), EmbeddingClient(httpClients), settings.settings.map { it.tools.memory })

    private val networkWatch = NetworkWatch(appContext)
    val health = DeviceHealth(appContext, networkWatch, { visibility.isVisible.value }, { BackgroundWorkService.running })
    val keepAlive = WorkKeepAlive(appContext, networkWatch, health)

    val chatGptAuth = ChatGptAuthClient(httpClients)
    private val chatGptAuthorizer = ChatGptTokenAuthorizer(settings, chatGptAuth)
    val skills = SkillStore(File(appContext.filesDir, SKILLS_DIR))
    val skillInstaller = SkillInstaller(httpClients, skills)
    val skillSearch = SkillSearchClient(httpClients)
    val backup = BackupManager(appContext, database.chatDao(), database.messageDao(), database.folderDao(), database.memoryDao(), settings, attachments, skills)
    val completions = ChatCompletionClient(httpClients, health.streamDiagnostics(), chatGptAuthorizer)
    val modelCatalogClient = ModelCatalogClient(httpClients, chatGptAuthorizer)
    val voiceList = VoiceListClient(httpClients)
    val modelCatalog = ModelCatalog(modelCatalogClient, File(appContext.filesDir, MODEL_CATALOG_DIR))
    val transcriptions = TranscriptionClient(httpClients)
    val voicePreviews = VoicePreviewPlayer(httpClients, appContext.cacheDir, applicationScope)
    val inlineMedia = InlineMedia(appContext, visibility, applicationScope)
    val systemPrompt = SystemPromptRenderer(DeviceInfoProvider(context))

    val screenContext = ScreenContextStore()
    val shellAccess = ShellAccess(appContext)
    private val uploads = File(appContext.filesDir, UPLOADS_DIR)
    val deviceFiles = DeviceFiles(shellAccess.workspace, attachments.directory, File(appContext.cacheDir, FILE_STAGING_DIR), uploads)
    private val revisionBlobs = RevisionBlobs(File(appContext.filesDir, REVISIONS_DIR))
    private val fileSnapshots = FileSnapshots(deviceFiles)
    val fileHistory = FileHistory(database.revisionDao(), revisionBlobs, fileSnapshots)
    val changeRollback = ChangeRollback(database.revisionDao(), revisionBlobs, deviceFiles, fileSnapshots)
    val library = FileLibrary(
        appContext.contentResolver,
        uploads,
        shellAccess.workspace,
        ChatSentFiles(database.messageDao(), attachments),
        removalFallback = RemovalFallback.firstOf(
            ShellRemoval(appContext.filesDir) { shellAccess.shell(ShellMode.SANDBOX) },
            ShellRemoval(appContext.filesDir) { shellAccess.privilegedShell(settings.current().tools.access) },
        ),
    )

    val python = PythonRuntime(appContext)
    val phoneControl = PhoneControl(appContext, assistant) {
        when {
            shellAccess.shizuku.status() == AccessStatus.READY -> shellAccess.shizuku
            shellAccess.root.status() == AccessStatus.READY -> shellAccess.root
            else -> null
        }
    }
    val phoneSounds = PhoneUseSounds(appContext)

    val prompts = UserPrompts()
    private val clockApp = ClockApp(appContext) { visibility.isVisible.value }
    private val mcpOAuth = McpOAuth(httpClients::current)
    val mcpSignIn = McpSignIn(mcpOAuth, settings)
    val mcp = McpToolbox(httpClients, attachments, prompts, mcpOAuth, ::saveMcpSession, applicationScope)

    // Deferred tools opened per chat; shared by SearchToolsTool and both conversation
    // runners (normal and incognito, keyed by chat id). Process-lifetime only.
    val openedTools = OpenedTools()

    // Filled in init once the registry exists; SearchToolsTool only calls it at search time.
    private lateinit var toolRegistryRef: ToolRegistry

    val tools = ToolRegistry(
        listOf(
            SearchToolsTool(
                registryProvider = { toolRegistryRef },
                openedProvider = openedTools::opened,
                onOpened = openedTools::open,
            ),
            WebSearchTool(WebSearcher(httpClients)),
            ReadWebpageTool(PageFetcher(httpClients)),
            WeatherTool(httpClients),
            ReadScreenTool(screenContext),
            PhoneScreenTool(phoneControl),
            PhoneScreenshotTool(phoneControl, attachments),
            PhoneActionTool(phoneControl, attachments),
            PhoneHandoffTool(phoneControl, prompts, phoneSounds, appContext),
            ShowUiTool(),
            ShowChartTool(),
            ShowDiagramTool(),
            AskUserTool(prompts),
            UseSkillTool(skills),
            TodoWriteTool(),
            MemorySaveTool(memories),
            MemoryUpdateTool(memories),
            MemoryDeleteTool(memories),
            MemorySearchTool(memories),
            RunCommandTool(shellAccess),
            StopCommandTool(),
            RunPythonTool(python, shellAccess.workspace, phoneControl),
            ReadPathTool(deviceFiles, attachments),
            WriteFileTool(deviceFiles, fileHistory),
            EditFileTool(deviceFiles, fileHistory),
            SendFilesTool(deviceFiles, attachments),
            SetReminderTool(reminders),
            ListRemindersTool(reminders),
            CancelReminderTool(reminders),
            SetAlarmTool(clockApp),
            SetTimerTool(clockApp),
            ListChatsTool(chats),
            ReadChatTool(chats),
            SearchMessagesTool(chats),
            ExportChatTool(chats, deviceFiles),
        ),
        sources = listOf(mcp),
        overflow = ToolOutputOverflow(File(shellAccess.workspace, ToolOutputOverflow.DIRECTORY)),
    )

    private suspend fun saveMcpSession(serverId: String, session: McpOAuthSession) = settings.updateTools { tools ->
        tools.copy(mcpServers = tools.mcpServers.map { if (it.id == serverId) it.copy(oauth = session) else it })
    }

    fun newVoiceRecorder() = VoiceRecorder(appContext)

    fun newSpeechSynthesizer(voice: VoiceSettings, agent: AgentProfile): SpeechSynthesizer {
        val provider = voice.speechProviderFor(agent.voice)
        return if (provider != null) {
            ProviderSpeechSynthesizer(httpClients, provider, appContext.cacheDir)
        } else {
            SystemSpeechSynthesizer(appContext, voice.language)
        }
    }

    val updates = UpdateChecker(httpClients, BuildConfig.VERSION_NAME)
    val updateDownloader = UpdateDownloader(appContext, applicationScope, BuildConfig.VERSION_NAME)

    val approvals = ToolApprovals()

    val deviceLock = DeviceLock(appContext, { assistantSettings.value?.lockGuard ?: LockGuard.BIOMETRIC })

    val conversations = ConversationRunner(
        chats, settings, completions, systemPrompt, tools, attachments, approvals, prompts,
        modelCatalog, GeneratedImages(attachments, httpClients), memories, skills, applicationScope, deviceLock, openedTools,
    )

    private val incognitoConversations = ConversationRunner(
        incognitoChats, settings, completions, systemPrompt, tools, incognitoAttachments, approvals, prompts,
        modelCatalog, GeneratedImages(incognitoAttachments, httpClients), memories, skills, applicationScope, deviceLock, openedTools, incognito = true,
    )

    fun chatSpace(incognito: Boolean): ChatSpace =
        if (incognito) ChatSpace(incognitoChats, incognitoConversations, incognitoAttachments) else ChatSpace(chats, conversations, attachments)

    init {
        toolRegistryRef = tools
        applicationScope.launch {
            settings.settings.map { it.tools.mcpServers }.distinctUntilChanged().collect(mcp::sync)
        }
        applicationScope.launch {
            settings.settings.map { it.tools.phoneUse }.distinctUntilChanged().collect { phoneControl.session.settings.value = it }
        }
        applicationScope.launch {
            conversations.drafts.collect { drafts ->
                drafts.forEach { (chatId, draft) ->
                    val awaiting = draft.toolCalls.firstOrNull { it.id == draft.awaitingCallId }
                    if (awaiting != null && awaiting.drivesPhone()) phoneControl.session.begin(chatId)
                }
                val active = phoneControl.session.chatId.value
                if (active != null && active !in drafts) phoneControl.session.end()
            }
        }
        listOf(conversations, incognitoConversations).forEach { runner ->
            applicationScope.launch {
                runner.activity.map { it.isNotEmpty() }.distinctUntilChanged().collect { busy ->
                    if (busy) withContext(Dispatchers.Main) { BackgroundWorkService.start(appContext) }
                }
            }
        }
        applicationScope.launch(Dispatchers.IO) { incognitoDirectory.deleteRecursively() }
    }

    private fun ToolCall.drivesPhone(): Boolean = name in PHONE_TOOLS || (name == RunPythonTool.NAME && runCatching { RunPythonTool.usesPhone(Json.parseToJsonElement(arguments).jsonObject) }.getOrDefault(false))

    private companion object {
        val PHONE_TOOLS = setOf(PhoneScreenTool.NAME, PhoneScreenshotTool.NAME, PhoneActionTool.NAME, PhoneHandoffTool.NAME)
        const val FILE_STAGING_DIR = "file-staging"
        const val UPLOADS_DIR = "uploads"
        const val REVISIONS_DIR = "revisions"
        const val MODEL_CATALOG_DIR = "model-catalog"
        const val SKILLS_DIR = "skills"
        const val INCOGNITO_DIR = "incognito"
    }
}
