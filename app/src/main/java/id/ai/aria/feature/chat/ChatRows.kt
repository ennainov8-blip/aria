package id.ai.aria.feature.chat

import id.ai.aria.ui.markdown.MarkdownContainers
import id.ai.aria.ui.markdown.MarkdownFences
import id.ai.aria.ui.markdown.Region

/**
 * Flattening of the chat timeline into LazyColumn rows.
 *
 * A finished, non-streaming reply whose text parts total more than
 * [ReplyTextSegments.SPLIT_THRESHOLD_CHARS] is split into one row per segment
 * (avatar, text segments, work, media, extras, footer) so a giant reply is no
 * longer composed and measured as a single LazyColumn item. Everything else
 * stays a single row rendered exactly as before.
 *
 * Spacing is carried explicitly as [ChatRow.gapAboveDp]: 20 between messages,
 * 8 between segments of one reply, 0 above the very first row. That reproduces
 * the previous `spacedBy(20.dp)` list arrangement plus the reply column's
 * `spacedBy(8.dp)` exactly, so the list arrangement itself becomes 0.
 *
 * Trade-off accepted by the user: each text segment has its own selection
 * container, so text selection / quote / copy stops at a segment boundary.
 * The footer copy button still copies the whole reply.
 */
sealed interface ChatRow {
    val key: String
    val messageId: String
    val gapAboveDp: Int

    data class User(val item: ChatItem.User, override val gapAboveDp: Int) : ChatRow {
        override val key: String get() = item.id
        override val messageId: String get() = item.id
    }

    data class Compaction(val item: ChatItem.Compaction, override val gapAboveDp: Int) : ChatRow {
        override val key: String get() = item.id
        override val messageId: String get() = item.id
    }

    data class LoadEarlier(val item: ChatItem.LoadEarlier, override val gapAboveDp: Int) : ChatRow {
        override val key: String get() = item.id
        override val messageId: String get() = item.id
    }

    data class WholeReply(val reply: ChatItem.Reply, override val gapAboveDp: Int) : ChatRow {
        override val key: String get() = reply.id
        override val messageId: String get() = reply.id
    }

    data class Segment(
        val reply: ChatItem.Reply,
        val segment: ReplySegment,
        val segmentIndex: Int,
        override val gapAboveDp: Int,
    ) : ChatRow {
        override val key: String get() = "${reply.id}#seg-$segmentIndex"
        override val messageId: String get() = reply.id
    }
}

sealed interface ReplySegment {
    data object Avatar : ReplySegment

    data class Text(
        val markdown: String,
        val partIndex: Int,
        val isStreaming: Boolean,
        val isStopped: Boolean,
    ) : ReplySegment

    data class Work(val part: ReplyPart.Work, val partIndex: Int) : ReplySegment

    data class Approval(val call: ToolCallUi) : ReplySegment

    data class Media(val part: ReplyPart.Media) : ReplySegment

    data class Chart(val part: ReplyPart.Chart) : ReplySegment

    data class Diagram(val part: ReplyPart.Diagram) : ReplySegment

    data class Error(val part: ReplyPart.Error) : ReplySegment

    data object Waiting : ReplySegment

    data class Retry(val notice: RetryNotice) : ReplySegment

    data class Buttons(val end: ReplyEnd) : ReplySegment

    data class Suggestions(val end: ReplyEnd) : ReplySegment

    data object ChangesBlock : ReplySegment

    data object Footer : ReplySegment
}

/**
 * Memoizes text segmentation per reply part for the lifetime of one message
 * list, so streaming updates (which rebuild the message list every token) do
 * not re-segment every historical long reply. A changed part content is
 * detected by length + hash and re-segmented. Main-thread only, like the
 * composition that owns it.
 */
class ReplySegmentCache {
    private data class Entry(val length: Int, val hash: Int, val segments: List<String>)

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    fun split(replyId: String, partIndex: Int, markdown: String): List<String> {
        val key = "$replyId#$partIndex"
        val hash = markdown.hashCode()
        entries[key]?.let { if (it.length == markdown.length && it.hash == hash) return it.segments }
        val segments = ReplyTextSegments.split(markdown)
        entries[key] = Entry(markdown.length, hash, segments)
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        return segments
    }

    private companion object {
        const val MAX_ENTRIES = 128
    }
}

object ChatRows {
    const val MESSAGE_GAP_DP = 20
    const val SEGMENT_GAP_DP = 8

    fun shouldSplit(reply: ChatItem.Reply): Boolean {
        if (reply.isActive) return false
        var total = 0
        for (part in reply.parts) {
            if (part is ReplyPart.Text) {
                if (part.isStreaming) return false
                total += part.content.length
            }
        }
        return total > ReplyTextSegments.SPLIT_THRESHOLD_CHARS
    }

    /**
     * Segments of one reply in reading order. With [split] false every text
     * part is a single segment, which is exactly the child list the reply
     * column rendered before segmentation existed.
     */
    fun segments(
        reply: ChatItem.Reply,
        split: Boolean,
        includeChangesBlock: Boolean,
        cache: ReplySegmentCache? = null,
    ): List<ReplySegment> = buildList {
        add(ReplySegment.Avatar)
        reply.parts.forEachIndexed { index, part ->
            when (part) {
                is ReplyPart.Text -> {
                    val pieces = if (split) {
                        cache?.split(reply.id, index, part.content) ?: ReplyTextSegments.split(part.content)
                    } else {
                        listOf(part.content)
                    }
                    pieces.forEach { piece ->
                        add(ReplySegment.Text(piece, index, part.isStreaming, part.isStopped))
                    }
                }
                is ReplyPart.Work -> {
                    add(ReplySegment.Work(part, index))
                    part.calls.firstOrNull { it.status == ToolStatus.AWAITING_APPROVAL }
                        ?.let { add(ReplySegment.Approval(it)) }
                }
                is ReplyPart.Media -> add(ReplySegment.Media(part))
                is ReplyPart.Chart -> add(ReplySegment.Chart(part))
                is ReplyPart.Diagram -> add(ReplySegment.Diagram(part))
                is ReplyPart.Error -> add(ReplySegment.Error(part))
            }
        }
        if (reply.isWaiting && reply.retry == null) add(ReplySegment.Waiting)
        reply.retry?.let { add(ReplySegment.Retry(it)) }
        reply.end?.let { end ->
            if (end.ui.buttons.isNotEmpty()) add(ReplySegment.Buttons(end))
            if (end.isLatest && end.ui.suggestions.isNotEmpty()) add(ReplySegment.Suggestions(end))
        }
        if (includeChangesBlock) add(ReplySegment.ChangesBlock)
        add(ReplySegment.Footer)
    }

    fun flatten(
        messages: List<ChatItem>,
        changesBlockIds: Set<String> = emptySet(),
        cache: ReplySegmentCache? = null,
    ): List<ChatRow> {
        val rows = mutableListOf<ChatRow>()
        fun messageGap(): Int = if (rows.isEmpty()) 0 else MESSAGE_GAP_DP
        for (item in messages) {
            when (item) {
                is ChatItem.User -> rows += ChatRow.User(item, messageGap())
                is ChatItem.Compaction -> rows += ChatRow.Compaction(item, messageGap())
                is ChatItem.LoadEarlier -> rows += ChatRow.LoadEarlier(item, messageGap())
                is ChatItem.Reply -> {
                    if (shouldSplit(item)) {
                        val segments = segments(item, split = true, includeChangesBlock = item.id in changesBlockIds, cache = cache)
                        segments.forEachIndexed { index, segment ->
                            rows += ChatRow.Segment(item, segment, index, if (index == 0) messageGap() else SEGMENT_GAP_DP)
                        }
                    } else {
                        rows += ChatRow.WholeReply(item, messageGap())
                    }
                }
            }
        }
        return rows
    }

    /**
     * Index in the reversed (LazyColumn) row list that a reveal/quote jump to
     * [messageId] should scroll to: the message's last row in reading order,
     * i.e. its first row in the reversed list. For a split reply that is the
     * footer segment, which lands exactly where the whole reply item landed
     * before segmentation (reverseLayout aligns the item's bottom edge).
     */
    fun revealIndex(reversedRows: List<ChatRow>, messageId: String): Int =
        reversedRows.indexOfFirst { it.messageId == messageId }
}

/**
 * Pure segmentation of one reply text part into markdown pieces of roughly
 * [MIN_SEGMENT_CHARS]..[MAX_SEGMENT_CHARS] characters.
 *
 * Cuts happen only at blank-line boundaries outside atomic constructs, so each
 * piece renders through the normal markdown pipeline exactly as that part of
 * the whole text did. Atomic (never cut inside): code fences, tables, lists
 * (including loose lists and indented continuations), blockquotes, display
 * math (`$$…$$`, `\[…\]`, and `\(`…`\)` which the math extractor also scans
 * across lines), indented code, raw HTML (`pre`/`script`/`style`/`textarea`/
 * comments), and callout/details containers.
 *
 * A part containing footnotes or link-reference definitions is never split:
 * both are resolved globally per part, so per-segment rendering would number
 * footnotes wrongly and lose reference definitions.
 */
object ReplyTextSegments {
    const val SPLIT_THRESHOLD_CHARS = 3_000
    const val MIN_SEGMENT_CHARS = 1_000
    const val MAX_SEGMENT_CHARS = 2_500

    fun split(markdown: String): List<String> {
        if (markdown.length <= MAX_SEGMENT_CHARS) return listOf(markdown)
        if (hasGlobalReferences(markdown)) return listOf(markdown)
        val blocks = blocks(markdown)
        if (blocks.size <= 1) return listOf(markdown)
        val groups = mutableListOf<MutableList<String>>()
        var current = mutableListOf<String>()
        var currentLength = 0
        fun flush() {
            if (current.isNotEmpty()) groups += current
            current = mutableListOf()
            currentLength = 0
        }
        for (block in blocks) {
            when {
                current.isEmpty() -> {
                    current += block
                    currentLength = block.length
                }
                currentLength + SEPARATOR.length + block.length <= MAX_SEGMENT_CHARS -> {
                    current += block
                    currentLength += SEPARATOR.length + block.length
                }
                else -> {
                    // Either the segment is already at target size, or the next
                    // block is a huge atomic construct that must stand alone;
                    // both flush what we have instead of overshooting further.
                    flush()
                    current += block
                    currentLength = block.length
                }
            }
        }
        flush()
        rebalanceTail(groups)
        val segments = groups.map { it.joinToString(SEPARATOR) }
        return if (segments.size <= 1) listOf(markdown) else segments
    }

    /**
     * A short tail segment borrows blocks from its predecessor so the last
     * segment also lands near the target size, when that keeps both in range.
     */
    private fun rebalanceTail(groups: MutableList<MutableList<String>>) {
        if (groups.size < 2) return
        fun length(group: List<String>): Int =
            group.sumOf { it.length } + SEPARATOR.length * (group.size - 1).coerceAtLeast(0)
        val tail = groups.last()
        val previous = groups[groups.lastIndex - 1]
        while (length(tail) < MIN_SEGMENT_CHARS && previous.size > 1) {
            val block = previous.last()
            if (length(tail) + SEPARATOR.length + block.length > MAX_SEGMENT_CHARS) break
            if (length(previous) - SEPARATOR.length - block.length < MIN_SEGMENT_CHARS) break
            previous.removeAt(previous.lastIndex)
            tail.add(0, block)
        }
    }

    private const val SEPARATOR = "\n\n"

    private fun hasGlobalReferences(markdown: String): Boolean {
        var fence: String? = null
        for (rawLine in markdown.split('\n')) {
            val line = rawLine.trimEnd('\r')
            val insideFence = fence != null
            fence = MarkdownFences.next(fence, line)
            if (insideFence || fence != null) continue
            if (line.contains("[^")) return true
            if (LINK_REFERENCE_DEFINITION.containsMatchIn(line)) return true
        }
        return false
    }

    private val LINK_REFERENCE_DEFINITION = Regex("""^ {0,3}(?:> ?)?\[[^\]]+]:[ \t]*\S""")

    private fun blocks(markdown: String): List<String> {
        val result = mutableListOf<String>()
        for (region in MarkdownContainers.regions(markdown)) {
            when (region) {
                is Region.Plain -> result += plainBlocks(markdown.substring(region.start, region.end))
                else -> markdown.substring(region.start, region.end).trim('\n', '\r')
                    .takeIf { it.isNotBlank() }?.let { result += it }
            }
        }
        return result
    }

    private fun plainBlocks(text: String): List<String> {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        val result = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            if (lines[index].isBlank()) {
                index++
                continue
            }
            val end = blockEnd(lines, index)
            result += lines.subList(index, end).joinToString("\n").trim('\n')
            index = end
        }
        return result
    }

    /**
     * End index (exclusive) of the block starting at [start]. A block normally
     * runs to the next blank line; it extends across blank lines only while an
     * atomic construct is open or the following lines still belong to the same
     * list / blockquote / indented code block. Over-extending is safe (the
     * segment text is unchanged, there are just fewer cut points); cutting
     * inside a construct is what must never happen.
     */
    private fun blockEnd(lines: List<String>, start: Int): Int {
        val first = lines[start]
        val isList = LIST_ITEM.containsMatchIn(first)
        val isQuote = QUOTE_LINE.containsMatchIn(first)
        val isIndentedCode = isIndented(first) && !isList
        var fence: String? = null
        var mathDisplay = false
        var mathParen = false
        var rawHtmlTag: String? = null
        var index = start
        while (index < lines.size) {
            val line = lines[index]
            if (line.isBlank()) {
                val next = nextNonBlank(lines, index)
                val continues = when {
                    next < 0 -> false
                    fence != null || mathDisplay || mathParen || rawHtmlTag != null -> true
                    isList -> LIST_ITEM.containsMatchIn(lines[next]) || isIndented(lines[next])
                    isQuote -> QUOTE_LINE.containsMatchIn(lines[next])
                    isIndentedCode -> isIndented(lines[next])
                    else -> false
                }
                if (!continues) return index
                index = next
                continue
            }
            val wasInFence = fence != null
            fence = MarkdownFences.next(fence, line)
            if (!wasInFence && fence == null) {
                val scanned = stripInlineCode(line)
                if (countOccurrences(scanned, "$$") % 2 == 1) mathDisplay = !mathDisplay
                if (scanned.contains("\\[") && !scanned.contains("\\]")) mathDisplay = true
                if (scanned.contains("\\]") && !scanned.contains("\\[")) mathDisplay = false
                if (scanned.contains("\\(") && !scanned.contains("\\)")) mathParen = true
                if (scanned.contains("\\)") && !scanned.contains("\\(")) mathParen = false
                rawHtmlTag = updateRawHtml(rawHtmlTag, line)
            }
            index++
        }
        return index
    }

    private fun nextNonBlank(lines: List<String>, from: Int): Int {
        var index = from
        while (index < lines.size && lines[index].isBlank()) index++
        return if (index < lines.size) index else -1
    }

    private fun isIndented(line: String): Boolean = line.startsWith("    ") || line.startsWith("\t") || line.startsWith("  ")

    private fun stripInlineCode(line: String): String =
        INLINE_CODE.replace(line.replace("\\$", ""), "")

    private fun countOccurrences(text: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val at = text.indexOf(needle, from)
            if (at < 0) return count
            count++
            from = at + needle.length
        }
    }

    private fun updateRawHtml(open: String?, line: String): String? {
        if (open != null) {
            return if (line.contains(open, ignoreCase = true)) null else open
        }
        val trimmed = line.trimStart()
        if (trimmed.startsWith("<!--")) return if (trimmed.contains("-->")) null else "-->"
        val tag = RAW_HTML_OPENING.find(trimmed)?.groupValues?.get(1)?.lowercase() ?: return null
        return if (trimmed.contains("</$tag", ignoreCase = true)) null else "</$tag"
    }

    private val LIST_ITEM = Regex("""^ {0,3}(?:[-*+]|\d{1,9}[.)])[ \t]+""")
    private val QUOTE_LINE = Regex("""^ {0,3}>""")
    private val INLINE_CODE = Regex("""`+[^`]*`+""")
    private val RAW_HTML_OPENING = Regex("""^<(pre|script|style|textarea)(?=[\s>])""", RegexOption.IGNORE_CASE)
}
