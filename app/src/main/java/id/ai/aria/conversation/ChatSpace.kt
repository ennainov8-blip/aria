package id.ai.aria.conversation

import id.ai.aria.data.attachments.AttachmentStore
import id.ai.aria.data.chat.ChatRepository

class ChatSpace(
    val chats: ChatRepository,
    val runner: ConversationRunner,
    val attachments: AttachmentStore,
)
