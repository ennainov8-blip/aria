package id.ai.aria.voice

import id.ai.aria.llm.sanitizeProviderError
import id.ai.aria.net.HttpStatusException

object SpeechFailure {
    private val providerMessage = Regex(""""message"\s*:\s*"((?:[^"\\]|\\.)*)"""")

    fun describe(error: Exception): String {
        val text = sanitizeProviderError(error.message ?: error.javaClass.simpleName, emptyList())
        if (error !is HttpStatusException) return text
        val detail = providerMessage.find(text)?.groupValues?.get(1)?.replace("\\\"", "\"") ?: return text
        return "HTTP ${error.code}: $detail"
    }
}
