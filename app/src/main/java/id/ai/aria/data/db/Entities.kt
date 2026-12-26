package id.ai.aria.data.db

import androidx.room.ColumnInfo
import id.ai.aria.data.settings.AgentProfile
import id.ai.aria.data.settings.ChatMode
import id.ai.aria.data.settings.ModelSelection
import id.ai.aria.llm.models.ReasoningEffort
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Entity(
    tableName = "chats",
    indices = [Index("updatedAt"), Index("folderId")],
    foreignKeys = [ForeignKey(entity = FolderEntity::class, parentColumns = ["id"], childColumns = ["folderId"], onDelete = ForeignKey.SET_NULL)],
)
@Serializable
data class ChatEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val providerId: String?,
    val modelId: String?,
    val reasoningEffort: String? = null,
    val folderId: String? = null,
    val iconKey: String? = null,
    val colorKey: String? = null,
    val shapeKey: String? = null,
    @ColumnInfo(defaultValue = "FIRST_MESSAGE") val titleSource: TitleSource = TitleSource.FIRST_MESSAGE,
    val archivedAt: Long? = null,
    val trashedAt: Long? = null,
    val agentId: String? = null,
    val leafId: String? = null,
    /** Explicit [ChatMode] name for this chat; null follows the agent, then the global default. */
    val mode: String? = null,
    /** Coding project folder for this chat; null until one is picked. */
    val projectPath: String? = null,
)

val ChatEntity.selection: ModelSelection?
    get() = if (providerId != null && !modelId.isNullOrBlank()) ModelSelection(providerId, modelId, reasoningEffort?.let(ReasoningEffort::fromWire)) else null

/** The chat's explicit mode, or null when unset or stored by a newer/older build. */
val ChatEntity.chatMode: ChatMode?
    get() = ChatMode.entries.firstOrNull { it.name == mode }

/**
 * The mode a chat runs in: the chat's own choice when set, else its agent's, else [fallback]
 * (the effective global default from ModeSettings). Old chats have a null mode column, so they
 * follow their agent/default instead of being pinned to Daily.
 */
fun resolveMode(chat: ChatEntity?, agent: AgentProfile, fallback: ChatMode): ChatMode =
    chat?.chatMode ?: agent.mode ?: fallback

@Serializable
enum class TitleSource { FIRST_MESSAGE, GENERATED, USER }

@Entity(tableName = "folders")
@Serializable
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val iconKey: String? = null,
    val colorKey: String? = null,
)

@Serializable
enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL, COMPACTION }

@Serializable
enum class MessageStatus { COMPLETE, STREAMING, ERROR, CANCELLED }

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["chatId", "createdAt"])],
)
@Serializable
data class MessageEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    val role: MessageRole,
    val content: String,
    val reasoning: String?,
    val status: MessageStatus,
    val errorText: String?,
    val createdAt: Long,
    val modelId: String?,
    val toolCallsJson: String?,
    val toolCallId: String?,
    val attachmentsJson: String? = null,
    val finishedAt: Long? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val contextNote: String? = null,
    val reasoningTraceJson: String? = null,
    val parentId: String? = null,
    val costUsd: Double? = null,
)

enum class MemoryTier { INSTANT, LONG_TERM }

@Entity(tableName = "memories", indices = [Index("tier")])
@Serializable
data class MemoryEntity(
    @PrimaryKey val id: String,
    val tier: MemoryTier,
    val title: String,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    val embedding: String? = null,
    val embeddingModel: String? = null,
)

@Entity(tableName = "reminders", indices = [Index("triggerAt")])
data class ReminderEntity(
    @PrimaryKey val id: String,
    val text: String,
    val triggerAt: Long,
    val chatId: String?,
    val createdAt: Long,
)
