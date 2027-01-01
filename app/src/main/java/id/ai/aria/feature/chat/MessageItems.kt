package id.ai.aria.feature.chat

import id.ai.aria.ui.components.AnimatedIcon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Content_copy
import com.composables.icons.materialsymbols.rounded.Edit
import com.composables.icons.materialsymbols.rounded.Error
import com.composables.icons.materialsymbols.rounded.Refresh
import com.composables.icons.materialsymbols.rounded.Stop_circle
import com.composables.icons.materialsymbols.rounded.Volume_up
import id.ai.aria.R
import id.ai.aria.feature.chat.diagram.DiagramCard
import id.ai.aria.feature.chat.lightbox.DocumentFormats
import id.ai.aria.data.changes.ReplyChanges
import id.ai.aria.data.settings.ChangesStyle
import id.ai.aria.data.settings.TypingStyle
import id.ai.aria.conversation.ApprovalDecision
import id.ai.aria.ui.avatar.AvatarHandoff
import id.ai.aria.ui.components.AgentAvatar
import id.ai.aria.ui.components.ShimmerText
import id.ai.aria.ui.components.copyText
import id.ai.aria.ui.text.QuoteMarks
import id.ai.aria.ui.text.asString
import id.ai.aria.ui.theme.LayoutMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

private val UserBubbleShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 6.dp, bottomStart = 24.dp)
private val MaxUserBubbleWidth = 320.dp
private val AvatarSize = 28.dp
private val ActionTouchSize = 36.dp
private val ActionIconSize = 18.dp
private const val DISABLED_ACTION_ALPHA = 0.38f

@Composable
fun UserMessage(
    message: ChatItem.User,
    modifier: Modifier = Modifier,
    onEdit: ((ChatItem.User) -> Unit)? = null,
    onSelectVersion: ((String) -> Unit)? = null,
) {
    var actionsShown by rememberSaveable(message.id) { mutableStateOf(false) }
    val quoteJump = LocalQuoteJump.current
    val onQuoteClick = remember(quoteJump, message.id) { quoteJump?.let { jump -> { quote: String -> jump(quote, message.id) } } }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val (previews, strip) = message.attachments.partition {
            DocumentFormats.shouldPreviewInline(it.name, it.sizeBytes)
        }
        previews.forEach { HtmlAttachmentPreview(it) }
        if (strip.isNotEmpty()) AttachmentStrip(strip)
        if (message.content.isNotEmpty() || message.versions != null) {
            Column(horizontalAlignment = Alignment.End) {
                if (message.content.isNotEmpty()) {
                    Surface(
                        onClick = { actionsShown = !actionsShown },
                        shape = UserBubbleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.widthIn(max = MaxUserBubbleWidth),
                    ) {
                        FoldableText(
                            text = message.content,
                            stateKey = message.id,
                            fadeColor = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            onQuoteClick = onQuoteClick,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = actionsShown || message.versions != null,
                    enter = expandVertically(LayoutMotion.settle()) + fadeIn(),
                    exit = shrinkVertically(LayoutMotion.settle()) + fadeOut(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        message.versions?.let { VersionSwitcher(it, onSelectVersion) }
                        AnimatedVisibility(
                            visible = actionsShown,
                            enter = expandHorizontally(LayoutMotion.settle()) + fadeIn(),
                            exit = shrinkHorizontally(LayoutMotion.settle()) + fadeOut(),
                        ) {
                            Row {
                                ActionIcon(MaterialSymbols.Rounded.Content_copy, stringResource(R.string.chat_copy)) {
                                    scope.launch { clipboard.copyText(QuoteMarks.plain(message.content)) }
                                    actionsShown = false
                                }
                                onEdit?.let { edit ->
                                    ActionIcon(MaterialSymbols.Rounded.Edit, stringResource(R.string.chat_edit)) {
                                        actionsShown = false
                                        edit(message)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AssistantReply(
    reply: ChatItem.Reply,
    showUsage: Boolean,
    typing: TypingStyle,
    isSpeaking: Boolean,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onToggleSpeech: () -> Unit,
    onSend: (String) -> Unit,
    onApproval: (ToolCallUi, ApprovalDecision) -> Unit,
    modifier: Modifier = Modifier,
    avatarHandoff: AvatarHandoff? = null,
    changes: ReplyChanges? = null,
    changesStyle: ChangesStyle = ChangesStyle.COMPACT,
    onOpenChanges: (() -> Unit)? = null,
    canSpeak: Boolean = true,
) {
    // A whole (unsplit) reply renders the same segment list a split reply
    // spreads over LazyColumn rows, as children of one 8.dp-spaced column.
    val includeChangesBlock = changes != null && onOpenChanges != null && changesStyle == ChangesStyle.BLOCK
    val segments = remember(reply, includeChangesBlock) {
        ChatRows.segments(reply, split = false, includeChangesBlock = includeChangesBlock)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        segments.forEachIndexed { index, segment ->
            key(index) {
                ReplySegmentContent(
                    reply, segment, showUsage, typing, isSpeaking, canSpeak,
                    onRegenerate, onContinue, onToggleSpeech, onSend, onApproval,
                    avatarHandoff, changes, changesStyle, onOpenChanges,
                )
            }
        }
    }
}

/**
 * One segment of a reply. In a split reply each segment is its own LazyColumn
 * row (its own selection container for text); in a whole reply these are the
 * column children. Either way the rendering is identical.
 */
@Composable
fun ReplySegmentContent(
    reply: ChatItem.Reply,
    segment: ReplySegment,
    showUsage: Boolean,
    typing: TypingStyle,
    isSpeaking: Boolean,
    canSpeak: Boolean,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onToggleSpeech: () -> Unit,
    onSend: (String) -> Unit,
    onApproval: (ToolCallUi, ApprovalDecision) -> Unit,
    avatarHandoff: AvatarHandoff? = null,
    changes: ReplyChanges? = null,
    changesStyle: ChangesStyle = ChangesStyle.COMPACT,
    onOpenChanges: (() -> Unit)? = null,
    // True only when this segment is its own LazyColumn row (split reply):
    // its height must be right on the first measure, see MarkdownContent.
    parseImmediately: Boolean = false,
) {
    val corner: (@Composable () -> Unit)? = if (changes != null && onOpenChanges != null && changesStyle == ChangesStyle.COMPACT) {
        { ChangesCorner(changes, onOpenChanges) }
    } else {
        null
    }
    when (segment) {
        is ReplySegment.Avatar -> {
            val awaitingAvatar = avatarHandoff?.isActive == true
            val opensWithWork = reply.parts.firstOrNull() is ReplyPart.Work
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                AgentAvatar(
                    isWorking = reply.isActive && !awaitingAvatar,
                    size = AvatarSize,
                    modifier = (avatarHandoff?.targetModifier() ?: Modifier).alpha(if (awaitingAvatar) 0f else 1f),
                )
                if (!opensWithWork) corner?.invoke()
            }
        }
        is ReplySegment.Text -> QuotableSelection {
            ReplyText(
                segment.markdown,
                segment.isStreaming,
                typing,
                isStopped = segment.isStopped,
                parseImmediately = parseImmediately,
            )
        }
        is ReplySegment.Work -> WorkBlock(segment.part, trailing = corner.takeIf { segment.partIndex == 0 })
        is ReplySegment.Approval -> ApprovalCard(segment.call, onDecision = { onApproval(segment.call, it) })
        is ReplySegment.Media -> MediaGallery(segment.part.attachments)
        is ReplySegment.Chart -> ChartCard(segment.part.spec)
        is ReplySegment.Diagram -> DiagramCard(segment.part.spec)
        is ReplySegment.Error -> ErrorNotice(
            segment.part.text.asString(),
            onContinue = onContinue.takeIf { reply.end?.isLatest == true },
        )
        is ReplySegment.Waiting -> ShimmerText(stringResource(R.string.chat_thinking))
        is ReplySegment.Retry -> RetryBanner(segment.notice)
        is ReplySegment.Buttons -> ReplyButtons(segment.end.ui.buttons, onSend)
        is ReplySegment.Suggestions -> SuggestionChips(segment.end.ui.suggestions, onSend)
        is ReplySegment.ChangesBlock -> if (changes != null && onOpenChanges != null) {
            ChangesChip(changes, onOpenChanges)
        }
        is ReplySegment.Footer -> ReplyFooter(reply, showUsage, isSpeaking, canSpeak, onRegenerate, onToggleSpeech)
    }
}

@Composable
private fun ReplyFooter(
    reply: ChatItem.Reply,
    showUsage: Boolean,
    isSpeaking: Boolean,
    canSpeak: Boolean,
    onRegenerate: () -> Unit,
    onToggleSpeech: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val end = reply.end
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (end != null && end.fullText.isNotEmpty()) {
            ActionIcon(MaterialSymbols.Rounded.Content_copy, stringResource(R.string.chat_copy)) { scope.launch { clipboard.copyText(end.fullText) } }
        }
        if (isSpeaking || (canSpeak && end != null && end.fullText.isNotEmpty())) {
            ActionIcon(
                if (isSpeaking) MaterialSymbols.Rounded.Stop_circle else MaterialSymbols.Rounded.Volume_up,
                stringResource(if (isSpeaking) R.string.chat_stop_speaking else R.string.chat_speak),
                onClick = onToggleSpeech,
            )
        }
        if (end != null && end.isLatest) {
            ActionIcon(MaterialSymbols.Rounded.Refresh, stringResource(R.string.chat_regenerate), onClick = onRegenerate)
        }
        val shownUsage = reply.usage?.takeIf { showUsage }
        val meta = listOfNotNull(
            replyDuration(reply)?.let(ReplyMetaFormat::duration)?.asString(),
            shownUsage?.let(ReplyMetaFormat::usage)?.asString(),
            shownUsage?.let(ReplyMetaFormat::cached)?.asString(),
        )
        if (meta.isNotEmpty()) {
            Text(
                meta.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = if (end == null) 0.dp else 6.dp),
            )
        }
    }
}

@Composable
private fun replyDuration(reply: ChatItem.Reply): Long? {
    if (!reply.isActive) return reply.finishedAt?.let { it - reply.startedAt }
    val now by produceState(System.currentTimeMillis(), reply.startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(TIMER_TICK_MS)
        }
    }
    return (now - reply.startedAt).coerceAtLeast(0)
}

private const val TIMER_TICK_MS = 100L
private const val RETRY_TICK_MS = 250L
private const val MILLIS_PER_SECOND = 1000.0
private const val RETRY_REASON_LINES = 2

@Composable
internal fun ActionIcon(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(ActionTouchSize)) {
        AnimatedIcon(
            icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else DISABLED_ACTION_ALPHA),
            modifier = Modifier.size(ActionIconSize),
        )
    }
}

@Composable
private fun RetryBanner(notice: RetryNotice) {
    val seconds by produceState(secondsLeft(notice), notice) {
        while (true) {
            value = secondsLeft(notice)
            delay(RETRY_TICK_MS)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ShimmerText(
            if (seconds > 0) stringResource(R.string.chat_retry_waiting, seconds, notice.attempt, notice.limit)
            else stringResource(R.string.chat_retry_now, notice.attempt, notice.limit),
        )
        Text(
            notice.reason.asString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = RETRY_REASON_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun secondsLeft(notice: RetryNotice): Int =
    ceil((notice.resumesAt - System.currentTimeMillis()).coerceAtLeast(0) / MILLIS_PER_SECOND).toInt()

@Composable
private fun ErrorNotice(text: String, onContinue: (() -> Unit)?) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = if (onContinue == null) 14.dp else 6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Icon(MaterialSymbols.Rounded.Error, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (onContinue != null) {
                TextButton(
                    onClick = onContinue,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
                    modifier = Modifier.align(Alignment.End),
                ) { Text(stringResource(R.string.chat_error_continue)) }
            }
        }
    }
}
