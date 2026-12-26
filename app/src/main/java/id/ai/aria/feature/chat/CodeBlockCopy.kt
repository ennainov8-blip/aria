package id.ai.aria.feature.chat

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
 * Code text as displayed, without fence or language label: the region between
 * the opening fence line and the closing fence (or the indented lines), then
 * [String.replaceIndent] like the renderer, which drops the common markdown
 * indent and blank first/last lines. Blank lines in the middle are kept and
 * the copy never ends with a trailing newline.
 */
internal fun codeFenceText(content: String, node: ASTNode): String {
    val children = node.children
    val openingLineEnd = children.firstOrNull { it.type == MarkdownTokenTypes.EOL }?.endOffset ?: return ""
    val closingFenceStart = children.firstOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_END }?.startOffset
        ?: node.endOffset
    if (closingFenceStart <= openingLineEnd) return ""
    return content.substring(openingLineEnd, closingFenceStart).replaceIndent().trimEnd('\n')
}

internal fun codeBlockText(content: String, node: ASTNode): String {
    val children = node.children
    if (children.isEmpty()) return ""
    return content.substring(children.first().startOffset, children.last().endOffset).replaceIndent().trimEnd('\n')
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
    Box(Modifier.fillMaxWidth()) {
        content()
        Surface(
            onClick = {
                scope.launch { clipboard.copyText(code) }
                copied = true
            },
            shape = RoundedCornerShape(COPY_BUTTON_CORNER),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = COPY_BUTTON_ELEVATION,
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
private val COPY_BUTTON_ELEVATION = 1.dp
private val COPY_BUTTON_INSET = 6.dp
private val COPY_BUTTON_PADDING_H = 8.dp
private val COPY_BUTTON_PADDING_V = 8.dp
private val COPY_ICON_SIZE = 16.dp
private val COPY_LABEL_GAP = 4.dp
