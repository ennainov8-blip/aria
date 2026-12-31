package id.ai.aria.feature.settings

import id.ai.aria.llm.KNOWN_KEY_PATTERN
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val INVISIBLE_CHARS = setOf('\uFEFF', '\u200B', '\u200C', '\u200D', '\u2060')

/**
 * Cleans a pasted provider field (base URL or API key): a multi-line paste
 * such as "address\nkey" copied from a note keeps only its first non-blank
 * line, and invisible characters and edge whitespace are dropped, so what the
 * field shows is exactly what gets saved.
 */
internal fun cleanProviderFieldInput(raw: String): String =
    raw.lineSequence()
        .map { line -> line.filterNot { it in INVISIBLE_CHARS }.trim() }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()

enum class BaseUrlProblem { INVALID, CONTAINS_KEY }

/**
 * Why a base URL cannot be saved, or null when it is fine (blank included:
 * the format default applies). Whitespace inside the address and a known key
 * shape stuck to the path or query are rejected; ordinary proxy paths pass.
 */
internal fun baseUrlProblem(raw: String): BaseUrlProblem? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() }) return BaseUrlProblem.INVALID
    val url = trimmed.toHttpUrlOrNull() ?: return BaseUrlProblem.INVALID
    val pathAndQuery = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
    if (KNOWN_KEY_PATTERN.containsMatchIn(pathAndQuery)) return BaseUrlProblem.CONTAINS_KEY
    return null
}
