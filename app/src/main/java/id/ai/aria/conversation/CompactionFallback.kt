package id.ai.aria.conversation

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.llm.ProviderException
import id.ai.aria.ui.text.QuoteMarks
import kotlinx.coroutines.CancellationException

/** The model answered, but with nothing usable (empty summary, unparseable label). */
class EmptyModelOutputException(message: String = "The model returned an empty summary") : Exception(message)

/**
 * Whether [error] is specific to the auxiliary model choice — the model is unknown or
 * unsupported, the provider rejects that model or its configuration, or the output was
 * empty/unusable — so trying the main model once can plausibly succeed.
 *
 * General failures (network, timeout, rate limit, provider 5xx, cancellation) return
 * false: the caller skips compaction best-effort and keeps the intact history instead
 * of falling back. A bare HTTP 401/403 is general too — it blames the key or account,
 * not the model choice — and only counts as specific when the provider message carries
 * an explicit model-rejection phrase below. The error message is only inspected here,
 * never logged or shown by this classification, so provider error text cannot leak
 * credentials through it.
 */
fun isAuxiliarySpecific(error: Throwable): Boolean = when (error) {
    is CancellationException -> false
    is EmptyModelOutputException -> true
    is ProviderException.InvalidConfiguration -> true
    is ProviderException.MalformedResponse -> true
    is ProviderException.Network -> false
    is ProviderException.Http -> error.code in AUXILIARY_SPECIFIC_HTTP_CODES ||
        AUXILIARY_SPECIFIC_MESSAGE_PARTS.any { part -> error.message.orEmpty().contains(part, ignoreCase = true) }
    else -> false
}

/**
 * Rejection codes that blame the chosen model/configuration, not the connection.
 * 401/403 are deliberately absent: auth failures are general unless the provider
 * message explicitly rejects the model (see [AUXILIARY_SPECIFIC_MESSAGE_PARTS]).
 */
private val AUXILIARY_SPECIFIC_HTTP_CODES = setOf(400, 404, 422)

/** Explicit model-rejection phrases some providers return under other (or no) codes. */
private val AUXILIARY_SPECIFIC_MESSAGE_PARTS = listOf(
    "model not found",
    "model_not_found",
    "unknown model",
    "invalid model",
    "no such model",
    "model does not exist",
    "unsupported model",
    "model is not supported",
    "model not supported",
    "not a valid model",
)

/**
 * The reason shown when a manual compaction fails: a generic message plus the HTTP
 * status code when there is one. The provider error body / [Throwable.message] is
 * never included, since it can echo request details or credentials.
 */
fun sanitizedCompactFailureReason(error: Throwable): String =
    if (error is ProviderException.Http && error.code in 100..599) {
        "The provider request failed (HTTP ${error.code})"
    } else {
        "The summary request failed"
    }

/**
 * The exact fallback order: auxiliary model, then — only on an auxiliary-specific
 * failure — the main model once, then — only if that also fails model-specifically —
 * the deterministic local result. A general failure at any step propagates so the
 * caller can skip best-effort with the history intact. Without an auxiliary model
 * only [main] runs and its failure propagates, exactly as before this feature.
 */
suspend fun <T> withAuxiliaryFallback(
    auxiliary: (suspend () -> T)?,
    main: suspend () -> T,
    deterministic: () -> T,
): T {
    if (auxiliary == null) return main()
    try {
        return auxiliary()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isAuxiliarySpecific(e)) throw e
    }
    try {
        return main()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isAuxiliarySpecific(e)) throw e
        return deterministic()
    }
}

/**
 * A local summary built without any model call, so the history can still be
 * compacted and continued: the chat title when there is one, the last user
 * message (bounded, so compaction actually shrinks the context), and every
 * tool ever called, in first-use order. Always non-empty.
 */
fun deterministicSummary(title: String?, history: List<MessageEntity>): String {
    val tools = history.flatMap { TurnAssembler.decodeToolCalls(it.toolCallsJson) }.map { it.name }.distinct()
    val lastUser = history.lastOrNull { it.role == MessageRole.USER }?.content
        ?.let(QuoteMarks::plain)?.trim()?.takeIf { it.isNotEmpty() }
    return buildString {
        appendLine("Local summary (no model was available to summarize this conversation):")
        title?.trim()?.takeIf { it.isNotEmpty() }?.let { appendLine("Chat title: $it") }
        lastUser?.let {
            val bounded = if (it.length <= LAST_USER_MAX_CHARS) it else it.take(LAST_USER_MAX_CHARS).trimEnd() + "…"
            appendLine("Last user message: $bounded")
        }
        append("Tools used: ").append(if (tools.isEmpty()) "none" else tools.joinToString(", "))
    }
}

private const val LAST_USER_MAX_CHARS = 2_000
