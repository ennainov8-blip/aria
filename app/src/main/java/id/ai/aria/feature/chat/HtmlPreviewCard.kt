package id.ai.aria.feature.chat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Description
import com.composables.icons.materialsymbols.rounded.Open_in_new
import id.ai.aria.App
import id.ai.aria.R
import id.ai.aria.data.attachments.Attachment
import id.ai.aria.feature.chat.lightbox.DocumentFormats
import id.ai.aria.feature.chat.lightbox.PageView
import id.ai.aria.feature.chat.lightbox.rememberFileOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Inline preview of an HTML attachment in the chat: the page itself, live and
 * tappable, in a fixed-height card. The header and expand button open the
 * full-screen document viewer; taps inside the page go to the page.
 *
 * Callers only route attachments [DocumentFormats.shouldPreviewInline]
 * accepts here; anything unreadable or bigger on disk than recorded falls
 * back to the plain file pill.
 */
@Composable
fun HtmlAttachmentPreview(attachment: Attachment, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = (context.applicationContext as App).container.attachments
    val openInApp = rememberFileOpener()
    val expand = { openInApp(store.viewable(attachment)) }

    // Read off the main thread, once per attachment. The card keeps its final
    // height while loading so the chat list does not jump when text arrives.
    val state by produceState<PreviewState>(initialValue = PreviewState.Loading, attachment.id) {
        value = withContext(Dispatchers.IO) {
            try {
                val file = store.file(attachment)
                if (file.length() > DocumentFormats.MAX_INLINE_PREVIEW_BYTES) {
                    PreviewState.Failed
                } else {
                    PreviewState.Ready(file.readText())
                }
            } catch (e: IOException) {
                PreviewState.Failed
            }
        }
    }
    when (val current = state) {
        PreviewState.Loading -> PreviewShell(attachment, onExpand = expand, modifier = modifier) {
            ContainedLoadingIndicator(Modifier.align(Alignment.Center))
        }
        PreviewState.Failed -> FilePill(attachment, onClick = expand)
        is PreviewState.Ready -> PreviewShell(attachment, onExpand = expand, modifier = modifier) {
            PageView(
                html = current.html,
                modifier = Modifier.fillMaxSize(),
                // The card goes live just by scrolling into view, so it
                // gets no network: local JavaScript and data: assets work,
                // CDN loads and beacons do not. The full-screen viewer
                // behind the expand button keeps network access.
                blockNetwork = true,
                onExternalUrl = { url ->
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.html_preview_no_app, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

private sealed interface PreviewState {
    data object Loading : PreviewState
    data object Failed : PreviewState
    data class Ready(val html: String) : PreviewState
}

@Composable
private fun PreviewShell(
    attachment: Attachment,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier.widthIn(max = PREVIEW_MAX_WIDTH).fillMaxWidth(),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onExpand).padding(start = 14.dp, end = 4.dp),
            ) {
                Icon(
                    MaterialSymbols.Rounded.Description,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    attachment.name,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onExpand) {
                    Icon(
                        MaterialSymbols.Rounded.Open_in_new,
                        contentDescription = stringResource(R.string.html_preview_expand, attachment.name),
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(PREVIEW_HEIGHT)
                    .clip(MaterialTheme.shapes.large),
            ) {
                content()
            }
        }
    }
}

private val PREVIEW_MAX_WIDTH = 360.dp
private val PREVIEW_HEIGHT = 320.dp
