package id.ai.aria.feature.chat

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Test

class CodeBlockCopyTest {
    private fun nodeOf(markdown: String, type: org.intellij.markdown.IElementType): ASTNode {
        val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(markdown)
        fun find(node: ASTNode): ASTNode? =
            if (node.type == type) node else node.children.firstNotNullOfOrNull(::find)
        return find(root) ?: error("no $type node in: $markdown")
    }

    private fun fence(markdown: String) = codeFenceText(markdown, nodeOf(markdown, MarkdownElementTypes.CODE_FENCE))

    private fun block(markdown: String) = codeBlockText(markdown, nodeOf(markdown, MarkdownElementTypes.CODE_BLOCK))

    @Test
    fun `fenced with language drops fence and language`() {
        assertEquals("val x = 1\nprintln(x)", fence("```kotlin\nval x = 1\nprintln(x)\n```\n"))
    }

    @Test
    fun `fenced without language`() {
        assertEquals("echo hi", fence("```\necho hi\n```\n"))
    }

    @Test
    fun `fenced keeps blank lines in the middle and inner indent`() {
        assertEquals(
            "fun a() {\n\n    return\n}",
            fence("```kotlin\nfun a() {\n\n    return\n}\n```\n"),
        )
    }

    @Test
    fun `fenced code containing triple backticks inside a longer fence`() {
        assertEquals("```\ninner\n```", fence("````markdown\n```\ninner\n```\n````\n"))
    }

    @Test
    fun `unclosed fence while streaming still copies what is there`() {
        assertEquals("val x = 1", fence("```kotlin\nval x = 1"))
    }

    @Test
    fun `empty fence copies empty text`() {
        assertEquals("", fence("```\n```\n"))
    }

    @Test
    fun `no trailing newline and trailing blank lines are dropped like the display`() {
        assertEquals("a", fence("```\na\n\n\n```\n"))
    }

    @Test
    fun `fence indented inside a list drops the common indent`() {
        assertEquals("code\n  indented", fence("- item\n\n  ```\n  code\n    indented\n  ```\n"))
    }

    @Test
    fun `indented block drops the markdown indent but keeps relative indent`() {
        assertEquals("line one\n    nested\nline two", block("    line one\n        nested\n    line two\n"))
    }

    @Test
    fun `indented block keeps blank lines in the middle`() {
        assertEquals("a\n\nb", block("    a\n\n    b\n"))
    }

    @Test
    fun `fenced common space indent is code and kept verbatim`() {
        assertEquals("    return 1\n        x=2", fence("```python\n    return 1\n        x=2\n```\n"))
    }

    @Test
    fun `fenced tab indent is kept verbatim`() {
        assertEquals("\tfmt.Println()", fence("```go\n\tfmt.Println()\n```\n"))
    }

    @Test
    fun `indented block strips exactly four spaces keeping extra indent`() {
        assertEquals("    only\n        more", block("        only\n            more\n"))
    }

    @Test
    fun `indented block strips exactly one tab keeping extra indent`() {
        assertEquals("code\n\tmore", block("\tcode\n\t\tmore\n"))
    }

    @Test
    fun `fence inside blockquote drops quote markers`() {
        assertEquals("val x=1", fence("> ```\n> val x=1\n> ```\n"))
    }

    @Test
    fun `fenced leading blank lines are kept`() {
        assertEquals("\n\ncode", fence("```\n\n\ncode\n```\n"))
    }

    @Test
    fun `tilde fence drops fence and language`() {
        assertEquals("x=1", fence("~~~python\nx=1\n~~~\n"))
    }

    @Test
    fun `fence info string with attributes is dropped whole`() {
        assertEquals("x=1", fence("```python {1,2} title=\"a.py\"\nx=1\n```\n"))
    }
}
