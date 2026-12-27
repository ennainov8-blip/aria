package id.ai.aria.feature.chat

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import id.ai.aria.tools.ReplyUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRowsTest {
    private fun paragraph(chars: Int, seed: String = "kata"): String {
        val unit = "$seed "
        return unit.repeat(chars / unit.length + 1).trim().take(chars).trimEnd()
    }

    private fun paragraphs(count: Int, charsEach: Int): String =
        (1..count).joinToString("\n\n") { paragraph(charsEach, "paragraf$it") }

    // --- ReplyTextSegments.split ---

    @Test
    fun `short text stays one segment`() {
        val text = paragraphs(3, 400)
        assertEquals(listOf(text), ReplyTextSegments.split(text))
    }

    @Test
    fun `long paragraphs split into target sized segments that rejoin to the original`() {
        val text = paragraphs(10, 700)
        val segments = ReplyTextSegments.split(text)
        assertTrue("expected several segments, got ${segments.size}", segments.size >= 3)
        segments.forEach { segment ->
            assertTrue("segment too long: ${segment.length}", segment.length <= ReplyTextSegments.MAX_SEGMENT_CHARS)
            assertTrue("segment too short: ${segment.length}", segment.length >= ReplyTextSegments.MIN_SEGMENT_CHARS)
        }
        assertEquals(text, segments.joinToString("\n\n"))
    }

    @Test
    fun `code fence with blank lines is never cut`() {
        val fence = "```kotlin\n" + (1..80).joinToString("\n\n") { "val x$it = $it" } + "\n```"
        val text = paragraphs(4, 700) + "\n\n" + fence + "\n\n" + paragraphs(4, 700)
        val segments = ReplyTextSegments.split(text)
        assertTrue(segments.size > 1)
        assertEquals(1, segments.count { it.contains("```kotlin") })
        val fenceSegment = segments.single { it.contains("```kotlin") }
        assertTrue(fenceSegment.contains(fence))
    }

    @Test
    fun `table stays whole in one segment`() {
        val table = buildString {
            append("| Kolom | Nilai |\n|---|---|\n")
            repeat(60) { append("| baris $it | ${"isi ".repeat(8)}|\n") }
        }.trimEnd()
        val text = paragraphs(4, 700) + "\n\n" + table + "\n\n" + paragraphs(4, 700)
        val segments = ReplyTextSegments.split(text)
        val tableSegment = segments.single { it.contains("| Kolom |") }
        assertTrue(tableSegment.contains(table))
    }

    @Test
    fun `loose ordered list is never cut so numbering cannot restart`() {
        val list = (1..40).joinToString("\n\n") { "$it. item nomor $it ${paragraph(60, "isi")}" }
        val text = paragraphs(3, 700) + "\n\n" + list + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val listSegment = segments.single { it.contains("1. item nomor 1") }
        assertTrue(listSegment.contains(list))
        assertTrue("list segment may exceed target", listSegment.length > ReplyTextSegments.MAX_SEGMENT_CHARS)
    }

    @Test
    fun `blockquote across blank lines stays whole`() {
        val quote = (1..30).joinToString("\n\n") { "> kutipan baris $it ${paragraph(50, "dalam")}" }
        val text = paragraphs(3, 700) + "\n\n" + quote + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val quoteSegment = segments.single { it.contains("> kutipan baris 1") }
        assertTrue(quoteSegment.contains(quote))
    }

    @Test
    fun `display math across blank lines stays whole`() {
        val math = "\$\$\n" + (1..30).joinToString("\n\n") { "x_$it + y_$it = z_$it" } + "\n\$\$"
        val text = paragraphs(3, 700) + "\n\n" + math + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val mathSegment = segments.single { it.contains("x_1") }
        assertTrue(mathSegment.contains(math))
    }

    @Test
    fun `bracket display math across blank lines stays whole`() {
        val math = "\\[\n" + (1..30).joinToString("\n\n") { "a_$it = b_$it" } + "\n\\]"
        val text = paragraphs(3, 700) + "\n\n" + math + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val mathSegment = segments.single { it.contains("a_1") }
        assertTrue(mathSegment.contains(math))
    }

    @Test
    fun `details container with blank lines stays whole`() {
        val details = "<details>\n<summary>Ringkasan</summary>\n\n" +
            paragraphs(6, 500) + "\n\n</details>"
        val text = paragraphs(3, 700) + "\n\n" + details + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val detailsSegment = segments.single { it.contains("<details>") }
        assertTrue(detailsSegment.contains(details))
    }

    @Test
    fun `callout stays whole`() {
        val callout = "> [!NOTE] Catatan\n" + (1..20).joinToString("\n") { "> isi callout $it ${paragraph(40, "note")}" }
        val text = paragraphs(3, 700) + "\n\n" + callout + "\n\n" + paragraphs(3, 700)
        val segments = ReplyTextSegments.split(text)
        val calloutSegment = segments.single { it.contains("[!NOTE]") }
        assertTrue(calloutSegment.contains(callout))
    }

    @Test
    fun `part with footnotes is never split`() {
        val text = paragraphs(8, 700) + "\n\nKlaim penting.[^1]\n\n[^1]: Sumbernya di sini."
        assertEquals(listOf(text), ReplyTextSegments.split(text))
    }

    @Test
    fun `part with link reference definitions is never split`() {
        val text = paragraphs(8, 700) + "\n\nLihat [dokumen][ref] ini.\n\n[ref]: https://example.com/dokumen"
        assertEquals(listOf(text), ReplyTextSegments.split(text))
    }

    @Test
    fun `footnote syntax inside a code fence does not block splitting`() {
        val text = paragraphs(6, 700) + "\n\n```\ncontoh [^1] di kode\n```\n\n" + paragraphs(4, 700)
        assertTrue(ReplyTextSegments.split(text).size > 1)
    }

    @Test
    fun `heading travels with the following paragraph when it fits`() {
        val text = paragraph(1_800, "awal") + "\n\n## Judul Bagian\n\n" + paragraph(600, "isi") +
            "\n\n" + paragraphs(4, 700)
        val segments = ReplyTextSegments.split(text)
        val headingSegment = segments.single { it.contains("## Judul Bagian") }
        assertTrue(headingSegment.contains("isi"))
    }

    @Test
    fun `one giant paragraph cannot split and stays whole`() {
        val text = paragraph(6_000, "raksasa")
        assertEquals(listOf(text), ReplyTextSegments.split(text))
    }

    // --- ChatRows.flatten ---

    private fun anchor(id: String) = MessageEntity(
        id = id, chatId = "c", role = MessageRole.ASSISTANT, content = "", reasoning = null,
        status = MessageStatus.COMPLETE, errorText = null, createdAt = 0, modelId = null,
        toolCallsJson = null, toolCallId = null,
    )

    private fun reply(
        id: String,
        parts: List<ReplyPart>,
        isActive: Boolean = false,
        end: ReplyEnd? = ReplyEnd(ReplyUi(emptyList(), emptyList()), fullText = "penuh", isLatest = true),
    ) = ChatItem.Reply(
        id = id, parts = parts, isActive = isActive, isWaiting = false,
        startedAt = 0, finishedAt = 1, usage = null, end = end, anchor = anchor(id),
    )

    private fun longText() = ReplyPart.Text(paragraphs(10, 700), isStreaming = false)

    @Test
    fun `short reply stays a whole row`() {
        val item = reply("r1", listOf(ReplyPart.Text(paragraphs(2, 500), isStreaming = false)))
        val rows = ChatRows.flatten(listOf(item))
        assertEquals(1, rows.size)
        assertTrue(rows.single() is ChatRow.WholeReply)
        assertEquals(0, rows.single().gapAboveDp)
        assertEquals("r1", rows.single().key)
    }

    @Test
    fun `long finished reply splits with exact gaps and keys`() {
        val user = ChatItem.User("u1", "halo", emptyList())
        val item = reply("r1", listOf(longText()))
        val rows = ChatRows.flatten(listOf(user, item))
        assertEquals(0, rows[0].gapAboveDp)
        val segmentRows = rows.drop(1).filterIsInstance<ChatRow.Segment>()
        assertEquals(rows.size - 1, segmentRows.size)
        assertTrue(segmentRows.size >= 5)
        assertEquals(ChatRows.MESSAGE_GAP_DP, segmentRows.first().gapAboveDp)
        segmentRows.drop(1).forEach { assertEquals(ChatRows.SEGMENT_GAP_DP, it.gapAboveDp) }
        segmentRows.forEachIndexed { index, row ->
            assertEquals("r1#seg-$index", row.key)
            assertEquals("r1", row.messageId)
        }
        assertTrue(segmentRows.first().segment is ReplySegment.Avatar)
        assertTrue(segmentRows.last().segment is ReplySegment.Footer)
        val textSegments = segmentRows.map { it.segment }.filterIsInstance<ReplySegment.Text>()
        assertTrue(textSegments.size >= 3)
    }

    @Test
    fun `active or streaming long reply never splits`() {
        val active = reply("r1", listOf(longText()), isActive = true, end = null)
        assertTrue(ChatRows.flatten(listOf(active)).single() is ChatRow.WholeReply)
        val streaming = reply(
            "r2",
            listOf(ReplyPart.Text(paragraphs(10, 700), isStreaming = true)),
        )
        assertTrue(ChatRows.flatten(listOf(streaming)).single() is ChatRow.WholeReply)
    }

    @Test
    fun `reply at the threshold does not split but above it does`() {
        val atThreshold = reply("r1", listOf(ReplyPart.Text(paragraph(3_000, "pas"), isStreaming = false)))
        assertFalse(ChatRows.shouldSplit(atThreshold))
        val above = reply("r2", listOf(ReplyPart.Text(paragraphs(6, 700), isStreaming = false)))
        assertTrue(ChatRows.shouldSplit(above))
    }

    @Test
    fun `buttons and suggestions are separate segments and changes block is opt-in`() {
        val end = ReplyEnd(
            ReplyUi(suggestions = listOf("lanjut"), buttons = emptyList()),
            fullText = "penuh", isLatest = true,
        )
        val item = reply("r1", listOf(longText()), end = end)
        val withoutChanges = ChatRows.flatten(listOf(item)).filterIsInstance<ChatRow.Segment>()
        assertEquals(1, withoutChanges.count { it.segment is ReplySegment.Suggestions })
        assertEquals(0, withoutChanges.count { it.segment is ReplySegment.Buttons })
        assertEquals(0, withoutChanges.count { it.segment is ReplySegment.ChangesBlock })
        val withChanges = ChatRows.flatten(listOf(item), changesBlockIds = setOf("r1"))
            .filterIsInstance<ChatRow.Segment>()
        assertEquals(1, withChanges.count { it.segment is ReplySegment.ChangesBlock })
        val changesIndex = withChanges.indexOfFirst { it.segment is ReplySegment.ChangesBlock }
        assertTrue(withChanges[changesIndex + 1].segment is ReplySegment.Footer)
    }

    @Test
    fun `mixed timeline keeps message gaps and reveal lands on the last segment`() {
        val messages = listOf(
            ChatItem.LoadEarlier,
            ChatItem.User("u1", "halo", emptyList()),
            reply("r1", listOf(longText())),
            ChatItem.Compaction("c1", 10, 5),
            ChatItem.User("u2", "lagi", emptyList()),
        )
        val rows = ChatRows.flatten(messages)
        assertEquals(0, rows.first().gapAboveDp)
        assertEquals(ChatRows.MESSAGE_GAP_DP, rows[1].gapAboveDp)
        val reversed = rows.asReversed()
        val reveal = ChatRows.revealIndex(reversed, "r1")
        val landed = reversed[reveal] as ChatRow.Segment
        assertTrue(landed.segment is ReplySegment.Footer)
        assertEquals("u2", reversed[ChatRows.revealIndex(reversed, "u2")].key)
        assertEquals(-1, ChatRows.revealIndex(reversed, "tidak-ada"))
    }

    @Test
    fun `segment cache reuses unchanged parts and recomputes changed ones`() {
        val cache = ReplySegmentCache()
        val text = paragraphs(10, 700)
        val first = cache.split("r1", 0, text)
        assertSame(first, cache.split("r1", 0, text))
        val changed = cache.split("r1", 0, paragraphs(8, 700))
        assertFalse(first === changed)
    }
}
