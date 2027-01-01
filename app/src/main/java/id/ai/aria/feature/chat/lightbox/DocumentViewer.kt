package id.ai.aria.feature.chat.lightbox

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import android.annotation.SuppressLint
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Content_copy
import com.composables.icons.materialsymbols.rounded.Open_in_new
import com.composables.icons.materialsymbols.rounded.Share
import com.composables.icons.materialsymbols.rounded.Visibility
import id.ai.aria.feature.settings.ChoicePill
import id.ai.aria.feature.settings.Choice
import id.ai.aria.R
import id.ai.aria.data.attachments.ByteSize
import id.ai.aria.data.attachments.TextFormats
import id.ai.aria.data.files.ViewableFile
import id.ai.aria.ui.files.openFile
import id.ai.aria.ui.files.shareFiles
import id.ai.aria.ui.components.copyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

object DocumentFormats {
    private val pageExtensions = setOf("html", "htm", "xhtml")
    private const val MAX_TEXT_BYTES = 2 * 1024 * 1024

    // Inline chat previews stay small: a page this size renders instantly and
    // keeps a WebView per visible card cheap. Bigger pages keep the file pill
    // and open in the full-screen viewer, which reads up to MAX_TEXT_BYTES.
    const val MAX_INLINE_PREVIEW_BYTES = 512 * 1024L

    fun isPage(name: String): Boolean = TextFormats.extension(name) in pageExtensions

    fun isViewable(file: ViewableFile): Boolean = isPage(file.name) || TextFormats.isText(file.mimeType, file.name)

    fun shouldPreviewInline(name: String, sizeBytes: Long): Boolean =
        isPage(name) && sizeBytes in 1..MAX_INLINE_PREVIEW_BYTES

    /**
     * Where a navigation from an inline preview goes. The preview itself is
     * loaded with loadDataWithBaseURL, so only in-page anchors stay inside;
     * web/mail/phone links leave to another app and every other scheme
     * (file:, content:, javascript:, intent:) is refused.
     */
    fun inlineNavigation(url: String): InlineNavigation = when {
        url.startsWith("about:blank") || url.startsWith("data:") -> InlineNavigation.STAY
        url.startsWith("https://") || url.startsWith("http://") ||
            url.startsWith("mailto:") || url.startsWith("tel:") -> InlineNavigation.OPEN_EXTERNAL
        else -> InlineNavigation.BLOCK
    }

    /**
     * Whether an automatic request from an inline preview must be refused.
     * The card goes live just by scrolling into view, so nothing it loads on
     * its own may reach the network: no CDN subresources, fetch/XHR, beacons
     * or websockets. Inline content (data:, blob:, about:) still renders,
     * and a link the user actually taps is a navigation, handled by
     * [inlineNavigation], not a request refused here.
     */
    fun blocksInlineRequest(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("wss://", ignoreCase = true) ||
            url.startsWith("ws://", ignoreCase = true) ||
            url.startsWith("ftp://", ignoreCase = true)

    internal fun readText(file: ViewableFile): DocumentText {
        val size = file.file.length()
        val bytes = file.file.inputStream().use { input -> input.readNBytes(MAX_TEXT_BYTES) }
        return DocumentText(bytes.decodeToString(), size, truncated = size > MAX_TEXT_BYTES)
    }
}

enum class InlineNavigation { STAY, OPEN_EXTERNAL, BLOCK }

internal class DocumentText(val text: String, val sizeBytes: Long, val truncated: Boolean) {
    val lines: List<String> by lazy { text.lines() }
}

private sealed interface DocumentState {
    data object Loading : DocumentState

    data object Failed : DocumentState

    data class Ready(val content: DocumentText) : DocumentState
}

private enum class DocumentMode(val label: Int) { PAGE(R.string.document_page), SOURCE(R.string.document_source) }

@Composable
internal fun DocumentViewer(document: ViewableFile, onDismiss: () -> Unit, onLeaveApp: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val isPage = DocumentFormats.isPage(document.name)
    var mode by rememberSaveable(document.file.path) { mutableStateOf(if (isPage) DocumentMode.PAGE else DocumentMode.SOURCE) }
    val state by produceState<DocumentState>(DocumentState.Loading, document.file.path) {
        value = withContext(Dispatchers.IO) {
            try {
                DocumentState.Ready(DocumentFormats.readText(document))
            } catch (e: IOException) {
                DocumentState.Failed
            }
        }
    }
    val ready = state as? DocumentState.Ready

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .systemBarsPadding(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                IconButton(onClick = onDismiss, shapes = IconButtonDefaults.shapes()) {
                    Icon(MaterialSymbols.Rounded.Close, contentDescription = stringResource(R.string.lightbox_close))
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(document.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ready?.let {
                        Text(
                            stringResource(R.string.document_details, ByteSize.describe(it.content.sizeBytes), it.content.lines.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                ready?.let { loaded ->
                    IconButton(onClick = {
                        scope.launch { clipboard.copyText(loaded.content.text) }
                        Toast.makeText(context, R.string.document_copied, Toast.LENGTH_SHORT).show()
                    }, shapes = IconButtonDefaults.shapes()) {
                        Icon(MaterialSymbols.Rounded.Content_copy, contentDescription = stringResource(R.string.document_copy))
                    }
                }
                val origin = document.origin
                val showInChat = LocalShowInChat.current
                if (origin != null && showInChat != null) {
                    IconButton(onClick = { onDismiss(); showInChat(origin) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(MaterialSymbols.Rounded.Visibility, contentDescription = stringResource(R.string.lightbox_show_in_chat))
                    }
                }
                IconButton(onClick = { context.shareFiles(listOf(document)); onLeaveApp() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(MaterialSymbols.Rounded.Share, contentDescription = stringResource(R.string.files_share))
                }
                IconButton(onClick = { context.openFile(document); onLeaveApp() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(MaterialSymbols.Rounded.Open_in_new, contentDescription = stringResource(R.string.lightbox_open))
                }
            }
            if (isPage) {
                ChoicePill(
                    choices = DocumentMode.entries.map { Choice(it, it.label) },
                    selected = mode,
                    onSelect = { mode = it },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
                    height = SWITCH_HEIGHT,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (val current = state) {
                    DocumentState.Loading -> ContainedLoadingIndicator(Modifier.align(Alignment.Center))
                    DocumentState.Failed -> Text(
                        stringResource(R.string.document_unreadable),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                    is DocumentState.Ready -> if (isPage && mode == DocumentMode.PAGE) PageView(current.content.text) else SourceView(current.content)
                }
            }
        }
    }
}

/**
 * Renders a saved HTML page. Used full-screen by [DocumentViewer] and inline
 * by the chat preview card. The WebView exists only while this is composed
 * and is destroyed on release, so a LazyColumn row scrolling away frees it.
 *
 * With [onExternalUrl] set (inline card), navigations are policed by
 * [DocumentFormats.inlineNavigation]: anchors stay, web/mail/phone links are
 * handed out, other schemes are refused. Without it (full-screen viewer)
 * links navigate inside the viewer as before.
 *
 * With [blockNetwork] set (inline card only) the page may not reach the
 * network on its own: the card goes live merely by scrolling into view, so
 * automatic subresource loads and beacons are refused while local
 * JavaScript and data: assets keep working. The full-screen viewer leaves
 * it off, because opening it is a deliberate tap.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PageView(
    html: String,
    modifier: Modifier = Modifier.fillMaxSize(),
    onExternalUrl: ((String) -> Unit)? = null,
    blockNetwork: Boolean = false,
) {
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                if (blockNetwork) {
                    settings.blockNetworkLoads = true
                    settings.blockNetworkImage = true
                }
                settings.domStorageEnabled = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                // Let vertical drags chain to the chat list at the page edge
                // instead of trapping the scroll inside the card.
                isNestedScrollingEnabled = true
                overScrollMode = android.view.View.OVER_SCROLL_NEVER
                if (onExternalUrl != null || blockNetwork) {
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: android.webkit.WebResourceRequest,
                        ): Boolean {
                            if (onExternalUrl == null) return false
                            return when (DocumentFormats.inlineNavigation(request.url.toString())) {
                                InlineNavigation.STAY -> false
                                InlineNavigation.OPEN_EXTERNAL -> {
                                    onExternalUrl(request.url.toString())
                                    true
                                }
                                InlineNavigation.BLOCK -> true
                            }
                        }

                        // Belt and braces beside blockNetworkLoads: refuse
                        // every automatic network request with an empty
                        // response, so fetch/beacon/subresource loads fail
                        // locally instead of leaving the phone. Tapped
                        // links never reach here; they are navigations,
                        // handed out above.
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: android.webkit.WebResourceRequest,
                        ): android.webkit.WebResourceResponse? =
                            if (blockNetwork && DocumentFormats.blocksInlineRequest(request.url.toString())) {
                                android.webkit.WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    java.io.ByteArrayInputStream(ByteArray(0)),
                                )
                            } else {
                                null
                            }
                    }
                }
            }
        },
        update = { view -> if (view.tag != html) { view.tag = html; view.loadDataWithBaseURL(null, html, PAGE_MIME, PAGE_ENCODING, null) } },
        onRelease = WebView::destroy,
        modifier = modifier,
    )
}

@Composable
private fun SourceView(content: DocumentText) {
    val numberWidth = content.lines.size.toString().length
    val code = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
            itemsIndexed(content.lines) { index, line ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        (index + 1).toString().padStart(numberWidth),
                        style = code,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(line, style = code, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                }
            }
            if (content.truncated) {
                item {
                    Text(
                        stringResource(R.string.document_truncated),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

private const val PAGE_MIME = "text/html"
private const val PAGE_ENCODING = "utf-8"
private val SWITCH_HEIGHT = 36.dp
