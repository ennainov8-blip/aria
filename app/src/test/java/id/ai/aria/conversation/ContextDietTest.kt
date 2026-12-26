package id.ai.aria.conversation

import id.ai.aria.data.attachments.Attachment
import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextDietTest {
    private var clock = 0L

    private fun image(id: String, name: String) = Attachment(id, name, "image/jpeg", 120_000, forModel = true)
    private fun textFile(id: String, name: String) = Attachment(id, name, "text/plain", 500, forModel = true)

    private fun row(
        role: MessageRole,
        content: String = "",
        attachments: List<Attachment> = emptyList(),
    ) = MessageEntity(
        id = "m${++clock}",
        chatId = "c",
        role = role,
        content = content,
        reasoning = null,
        status = MessageStatus.COMPLETE,
        errorText = null,
        createdAt = clock,
        modelId = null,
        toolCallsJson = null,
        toolCallId = null,
        attachmentsJson = Attachment.encode(attachments),
    )

    // ---- images -------------------------------------------------------------

    @Test
    fun `the last user message keeps its images and older user images become a note`() {
        val older = image("a1", "lama.jpg")
        val latest = image("a2", "baru.jpg")
        val history = listOf(
            row(MessageRole.USER, "lihat ini", listOf(older)),
            row(MessageRole.ASSISTANT, "oke"),
            row(MessageRole.USER, "dan ini", listOf(latest)),
        )

        val dieted = ContextDiet.diet(history)

        assertEquals(listOf(latest), Attachment.decode(dieted[2].attachmentsJson))
        assertEquals("dan ini", dieted[2].content)
        assertTrue(Attachment.decode(dieted[0].attachmentsJson).isEmpty())
        assertTrue(dieted[0].content.startsWith("lihat ini"))
        assertTrue(dieted[0].content.contains("Earlier attached image no longer sent"))
        assertTrue(dieted[0].content.contains("'lama.jpg'"))
        // The original history is not mutated.
        assertEquals(listOf(older), Attachment.decode(history[0].attachmentsJson))
        assertEquals("lihat ini", history[0].content)
    }

    @Test
    fun `when the last user message has no image no older image slips through`() {
        val older = image("a1", "lama.jpg")
        val history = listOf(
            row(MessageRole.USER, "lihat", listOf(older)),
            row(MessageRole.ASSISTANT, "oke"),
            row(MessageRole.USER, "lanjut teks saja"),
        )

        val dieted = ContextDiet.diet(history)

        assertTrue(Attachment.decode(dieted[0].attachmentsJson).isEmpty())
        assertTrue(dieted[0].content.contains("'lama.jpg'"))
        assertEquals("lanjut teks saja", dieted[2].content)
    }

    @Test
    fun `tool images from the last round stay while older tool images become a note`() {
        val oldShot = image("t1", "layar-lama.jpg")
        val newShot = image("t2", "layar-baru.jpg")
        val history = listOf(
            row(MessageRole.USER, "cek layar"),
            row(MessageRole.ASSISTANT, "sebentar"),
            row(MessageRole.TOOL, "(gambar layar)", listOf(oldShot)),
            row(MessageRole.ASSISTANT, "sudah saya lihat"),
            row(MessageRole.USER, "cek lagi"),
            row(MessageRole.ASSISTANT, "baik"),
            row(MessageRole.TOOL, "(gambar layar)", listOf(newShot)),
        )

        val dieted = ContextDiet.diet(history)

        assertTrue(Attachment.decode(dieted[2].attachmentsJson).isEmpty())
        assertTrue(dieted[2].content.contains("'layar-lama.jpg'"))
        assertEquals(listOf(newShot), Attachment.decode(dieted[6].attachmentsJson))
        assertEquals("(gambar layar)", dieted[6].content)
    }

    @Test
    fun `non image attachments are left alone`() {
        val notes = textFile("f1", "catatan.txt")
        val history = listOf(
            row(MessageRole.USER, "baca ini", listOf(notes)),
            row(MessageRole.ASSISTANT, "oke"),
            row(MessageRole.USER, "terima kasih"),
        )

        val dieted = ContextDiet.diet(history)

        assertEquals(listOf(notes), Attachment.decode(dieted[0].attachmentsJson))
        assertEquals("baca ini", dieted[0].content)
    }

    @Test
    fun `a history without a user message is left alone`() {
        val round = listOf(row(MessageRole.SYSTEM, "prompt"), row(MessageRole.ASSISTANT, "halo"))
        assertEquals(round, ContextDiet.diet(round))
    }

    // ---- tool results -------------------------------------------------------

    private fun toolHistory(count: Int = 30, longEvery: (Int) -> Boolean = { true }): List<MessageEntity> {
        val rows = mutableListOf(row(MessageRole.USER, "mulai"))
        repeat(count) { index ->
            val content = if (longEvery(index)) "x".repeat(5_000) else "pendek"
            rows += row(MessageRole.TOOL, content)
        }
        rows += row(MessageRole.ASSISTANT, "selesai")
        return rows
    }

    @Test
    fun `the newest six tool results stay whole`() {
        val history = toolHistory()
        val dieted = ContextDiet.diet(history)
        val toolRows = dieted.filter { it.role == MessageRole.TOOL }

        toolRows.takeLast(6).forEach { assertEquals("x".repeat(5_000), it.content) }
    }

    @Test
    fun `older long tool results keep head and tail around a notice`() {
        val history = toolHistory()
        val dieted = ContextDiet.diet(history)
        val toolRows = dieted.filter { it.role == MessageRole.TOOL }

        // Position 6 of 30: age 23 -> still compacted, not removed.
        val older = toolRows[6].content
        assertTrue(older.startsWith("x".repeat(2_000)))
        assertTrue(older.endsWith("x".repeat(2_000)))
        assertTrue(older.contains("older tool result compacted"))
        assertTrue(older.contains("originally 5000 characters"))
        assertTrue(older.length < 5_000)
        // Short results under the stale limit are not touched: every tool is long except index 7.
        val short = ContextDiet.diet(toolHistory(30) { it != 7 })
        assertEquals("pendek", short.filter { it.role == MessageRole.TOOL }[7].content)
    }

    @Test
    fun `very old tool results become the notice alone`() {
        val history = toolHistory()
        val dieted = ContextDiet.diet(history)
        val toolRows = dieted.filter { it.role == MessageRole.TOOL }

        val oldest = toolRows.first().content
        assertTrue(oldest.contains("older tool result removed from context"))
        assertTrue(oldest.contains("originally 5000 characters"))
        assertFalse(oldest.contains("xxxx"))
        // Age 24 is the boundary: position 5 of 30 -> age 24 -> removed.
        assertTrue(toolRows[5].content.contains("removed from context"))
        // Age 23 is still compacted: position 6.
        assertTrue(toolRows[6].content.contains("compacted"))
    }

    @Test
    fun `a spill path from tool output overflow is carried in the notice`() {
        val spill = "The full output (9000 characters) is saved in /data/user/0/id.ai.aria/files/workspace/.tool-output/run_command-abc.txt: " +
            "read the parts you need with read_path, using start_line to continue."
        val history = mutableListOf(row(MessageRole.USER, "mulai"))
        history += row(MessageRole.TOOL, spill + "\n" + "y".repeat(5_000))
        repeat(29) { history += row(MessageRole.TOOL, "x".repeat(5_000)) }
        history += row(MessageRole.ASSISTANT, "selesai")

        val dieted = ContextDiet.diet(history)
        val toolRows = dieted.filter { it.role == MessageRole.TOOL }

        assertTrue(toolRows.first().content.contains("/data/user/0/id.ai.aria/files/workspace/.tool-output/run_command-abc.txt"))
    }

    @Test
    fun `compacting tool results never mutates the stored history`() {
        val history = toolHistory()
        ContextDiet.diet(history)
        val toolRows = history.filter { it.role == MessageRole.TOOL }
        assertEquals(30, toolRows.size)
        toolRows.forEach { assertEquals(5_000, it.content.length) }
    }

    @Test
    fun `custom limits are honored`() {
        val history = toolHistory(count = 10)
        val dieted = ContextDiet.diet(history, ContextDiet.Limits(keepRecentToolResults = 2, staleToolChars = 1_000, clearAfterToolCalls = 5))
        val toolRows = dieted.filter { it.role == MessageRole.TOOL }

        assertEquals("x".repeat(5_000), toolRows.last().content)
        assertEquals("x".repeat(5_000), toolRows[toolRows.size - 2].content)
        // Position 6: age 3 -> below clearAfterToolCalls (5) -> compacted.
        assertTrue(toolRows[6].content.contains("compacted"))
        // Position 4: age 5 -> removed.
        assertTrue(toolRows[4].content.contains("removed from context"))
    }

    @Test
    fun `history without tool messages is returned unchanged`() {
        val history = listOf(row(MessageRole.USER, "hai"), row(MessageRole.ASSISTANT, "halo"))
        assertEquals(history, ContextDiet.diet(history))
    }

    @Test
    fun `a null attachments field stays null when nothing was dropped`() {
        val textOnly = row(MessageRole.USER, "tanpa lampiran")
        val latest = row(MessageRole.USER, "pesan terakhir")
        val dieted = ContextDiet.diet(listOf(textOnly, latest))
        assertNull(dieted[0].attachmentsJson)
        assertEquals("tanpa lampiran", dieted[0].content)
    }
}
