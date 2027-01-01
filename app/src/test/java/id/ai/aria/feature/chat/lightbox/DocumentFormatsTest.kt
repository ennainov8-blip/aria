package id.ai.aria.feature.chat.lightbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentFormatsTest {
    @Test
    fun `small html pages preview inline`() {
        assertTrue(DocumentFormats.shouldPreviewInline("index.html", 11 * 1024))
        assertTrue(DocumentFormats.shouldPreviewInline("page.HTM", 1))
        assertTrue(DocumentFormats.shouldPreviewInline("page.xhtml", DocumentFormats.MAX_INLINE_PREVIEW_BYTES))
    }

    @Test
    fun `big empty and non-html files keep the pill`() {
        assertFalse(DocumentFormats.shouldPreviewInline("index.html", DocumentFormats.MAX_INLINE_PREVIEW_BYTES + 1))
        assertFalse(DocumentFormats.shouldPreviewInline("index.html", 0))
        assertFalse(DocumentFormats.shouldPreviewInline("notes.txt", 11 * 1024))
        assertFalse(DocumentFormats.shouldPreviewInline("archive.html.zip", 11 * 1024))
        assertFalse(DocumentFormats.shouldPreviewInline("noextension", 11 * 1024))
    }

    @Test
    fun `inline navigation stays anchors, leaves web links, blocks the rest`() {
        assertEquals(InlineNavigation.STAY, DocumentFormats.inlineNavigation("about:blank#form"))
        assertEquals(InlineNavigation.OPEN_EXTERNAL, DocumentFormats.inlineNavigation("https://example.com/x"))
        assertEquals(InlineNavigation.OPEN_EXTERNAL, DocumentFormats.inlineNavigation("http://example.com"))
        assertEquals(InlineNavigation.OPEN_EXTERNAL, DocumentFormats.inlineNavigation("mailto:a@example.com"))
        assertEquals(InlineNavigation.OPEN_EXTERNAL, DocumentFormats.inlineNavigation("tel:+62000"))
        assertEquals(InlineNavigation.BLOCK, DocumentFormats.inlineNavigation("file:///sdcard/secret.txt"))
        assertEquals(InlineNavigation.BLOCK, DocumentFormats.inlineNavigation("content://com.example/data"))
        assertEquals(InlineNavigation.BLOCK, DocumentFormats.inlineNavigation("javascript:alert(1)"))
        assertEquals(InlineNavigation.BLOCK, DocumentFormats.inlineNavigation("intent://scan#Intent;scheme=zxing;end"))
    }

    @Test
    fun `inline preview refuses automatic network requests`() {
        assertTrue(DocumentFormats.blocksInlineRequest("https://cdn.example.com/lib.js"))
        assertTrue(DocumentFormats.blocksInlineRequest("http://tracker.example.com/beacon"))
        assertTrue(DocumentFormats.blocksInlineRequest("HTTPS://CDN.EXAMPLE.COM/lib.js"))
        assertTrue(DocumentFormats.blocksInlineRequest("wss://socket.example.com/live"))
        assertTrue(DocumentFormats.blocksInlineRequest("ws://socket.example.com/live"))
        assertTrue(DocumentFormats.blocksInlineRequest("ftp://files.example.com/x"))
    }

    @Test
    fun `inline preview keeps local content rendering`() {
        assertFalse(DocumentFormats.blocksInlineRequest("data:image/png;base64,iVBORw0KGgo="))
        assertFalse(DocumentFormats.blocksInlineRequest("data:text/css,body{color:red}"))
        assertFalse(DocumentFormats.blocksInlineRequest("blob:about:blank/1234"))
        assertFalse(DocumentFormats.blocksInlineRequest("about:blank"))
    }
}
