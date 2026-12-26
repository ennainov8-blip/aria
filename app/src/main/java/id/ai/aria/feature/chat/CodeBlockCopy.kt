package id.ai.aria.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Check
import com.composables.icons.materialsymbols.rounded.Content_copy
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import id.ai.aria.R
import id.ai.aria.ui.components.copyText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

/**
 * Code text verbatim, without fence or language label, assembled from the
 * parser's child nodes: markdown indentation and blockquote markers are
 * WHITE_SPACE children and are skipped, while CODE_FENCE_CONTENT / CODE_LINE
 * text is kept exactly as written (common indent included). Indented blocks
 * strip exactly the 4-space / 1-tab markdown indent per line. Blank lines
 * are bare EOL children and are kept; the copy never ends with a trailing
 * newline.
 */
internal fun codeFenceText(content: String, node: ASTNode): String {
    val text = StringBuilder()
    var pastOpeningLine = false
    for (child in node.children) {
        when (child.type) {
            MarkdownTokenTypes.EOL -> if (pastOpeningLine) text.append('\n') else pastOpeningLine = true
            MarkdownTokenTypes.CODE_FENCE_CONTENT -> text.append(content, child.startOffset, child.endOffset)
        }
    }
    return text.toString().trimEnd('\n')
}

internal fun codeBlockText(content: String, node: ASTNode): String {
    val text = StringBuilder()
    for (child in node.children) {
        when (child.type) {
            MarkdownTokenTypes.EOL -> text.append('\n')
            MarkdownTokenTypes.CODE_LINE -> {
                val line = content.substring(child.startOffset, child.endOffset)
                text.append(if (line.startsWith('\t')) line.drop(1) else line.removePrefix("    "))
            }
        }
    }
    return text.toString().trimEnd('\n')
}

@Composable
internal fun CodeBlockWithCopy(model: MarkdownComponentModel, fenced: Boolean, content: @Composable () -> Unit) {
    val code = remember(model.content, model.node) {
        if (fenced) codeFenceText(model.content, model.node) else codeBlockText(model.content, model.node)
    }
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_FEEDBACK_MS)
            copied = false
        }
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // Reserve a gutter on the right so the copy button never covers code
    // text, however long the first (or only) line is. The outer background
    // matches the code background, so the gutter reads as part of the block;
    // it widens while the "Copied" label is showing for the same reason.
    // Deliberately not animated: animating the gutter recomposed and
    // relaid out the whole highlighted code block every frame, twice per
    // tap, which read as scroll jank around code blocks.
    val gutter = if (copied) COPY_GUTTER_COPIED else COPY_GUTTER
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(MARKDOWN_BLOCK_CORNER)),
    ) {
        Box(Modifier.padding(end = gutter)) { content() }
        Surface(
            onClick = {
                scope.launch { clipboard.copyText(code) }
                copied = true
            },
            shape = RoundedCornerShape(COPY_BUTTON_CORNER),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            // No shadow: one shadow per code block is redrawn on every
            // scroll frame, and the contrasting fill already separates
            // the button from the code background.
            shadowElevation = 0.dp,
            modifier = Modifier.align(Alignment.TopEnd).padding(COPY_BUTTON_INSET),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = COPY_BUTTON_PADDING_H, vertical = COPY_BUTTON_PADDING_V),
            ) {
                Icon(
                    if (copied) MaterialSymbols.Rounded.Check else MaterialSymbols.Rounded.Content_copy,
                    contentDescription = stringResource(if (copied) R.string.chat_code_copied else R.string.chat_code_copy),
                    modifier = Modifier.size(COPY_ICON_SIZE),
                )
                if (copied) {
                    Text(
                        stringResource(R.string.chat_code_copied),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(start = COPY_LABEL_GAP),
                    )
                }
            }
        }
    }
}

private const val COPIED_FEEDBACK_MS = 1_600L
private val COPY_BUTTON_CORNER = 10.dp
private val COPY_BUTTON_INSET = 6.dp
private val COPY_BUTTON_PADDING_H = 10.dp
private val COPY_BUTTON_PADDING_V = 10.dp
private val COPY_ICON_SIZE = 16.dp
private val COPY_LABEL_GAP = 4.dp

// Inset + button (icon + padding) + breathing room. The breathing room
// matches what the wider copied gutter leaves beside the feedback label
// (~14dp), so code text sits the same distance from the button in both
// states instead of crowding it until tapped.
private val COPY_GUTTER = 56.dp
private val COPY_GUTTER_COPIED = 104.dp
