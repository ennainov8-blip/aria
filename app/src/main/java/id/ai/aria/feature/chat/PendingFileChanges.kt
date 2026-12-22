package id.ai.aria.feature.chat

import id.ai.aria.data.changes.ReplyChanges

object PendingFileChanges {
    fun countAfter(messages: List<ChatItem>, changes: Map<String, ReplyChanges>, messageId: String): Int =
        messages.dropWhile { it.id != messageId }.drop(1)
            .flatMap { item -> changes[item.id]?.files.orEmpty() }
            .filterNot { it.rolledBack }
            .map { it.path }
            .toSet()
            .size
}
