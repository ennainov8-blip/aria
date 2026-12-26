package id.ai.aria.feature.chat

/**
 * Retains parsed markdown outside composition.
 *
 * A reply is a single LazyColumn item taller than the viewport. When it
 * leaves the composition and scrolls back in, `rememberMarkdownState`
 * starts over: the block renders empty while it re-parses, then pops in
 * at full height — the flicker felt when crossing between two long
 * replies. Keeping the parse here makes re-entry render the final
 * content in the first frame.
 *
 * Generic over the parsed value so unit tests can exercise the cache
 * without loading the markdown library (compiled for a newer JVM than
 * the unit-test runtime). The shared instance lives in MarkdownContent.
 */
class MarkdownParseCache<T>(private val capacity: Int, private val parser: (String) -> T) {
    private val entries = object : LinkedHashMap<String, T>(capacity, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>): Boolean = size > capacity
    }

    @Synchronized
    fun parse(markdown: String): T = entries.getOrPut(markdown) { parser(markdown) }

    private companion object {
        const val LOAD_FACTOR = 0.75f
    }
}
