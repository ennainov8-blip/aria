package id.ai.aria.llm

/**
 * Shapes of well-known API keys. Conservative on purpose: a prefix plus a long
 * token body, so ordinary proxy paths like `/sk-gateway/v1` never match.
 */
internal val KNOWN_KEY_PATTERN = Regex(
    """(?:pt_live_|sk-ant-|sk-proj-|xai-|gsk_|hf_)[A-Za-z0-9_-]{8,}""" +
        """|sk-[A-Za-z0-9_-]{16,}""" +
        """|AIza[A-Za-z0-9_-]{10,}""",
)

private val BEARER_PATTERN = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""")

private const val REDACTED = "[redacted]"

/**
 * Keeps a provider's own error wording (retry and fallback classification read
 * phrases from it) while removing anything that looks like a credential: the
 * provider's own key and tokens first, then known key shapes and bearer values
 * a server might echo back.
 */
internal fun sanitizeProviderError(text: String, secrets: Collection<String>): String {
    var sanitized = text
    secrets.map { it.trim() }.filter { it.length >= 4 }.forEach { secret ->
        sanitized = sanitized.replace(secret, REDACTED)
    }
    sanitized = KNOWN_KEY_PATTERN.replace(sanitized, REDACTED)
    sanitized = BEARER_PATTERN.replace(sanitized, "Bearer $REDACTED")
    return sanitized
}
