package id.ai.aria.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.ai.aria.App
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Search
import id.ai.aria.ui.components.SearchOverlay
import id.ai.aria.R
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.ui.components.rememberSectionFolds
import id.ai.aria.ui.components.SaveAction
import id.ai.aria.ui.components.SettingsScaffold
import id.ai.aria.ui.components.ToolCategory
import kotlinx.coroutines.launch

@Composable
fun ToolSettingsScreen(onBack: () -> Unit) {
    val container = (LocalContext.current.applicationContext as App).container
    val scope = rememberCoroutineScope()
    var tools by remember { mutableStateOf<ToolSettings?>(null) }
    var saved by remember { mutableStateOf<ToolSettings?>(null) }

    LaunchedEffect(Unit) { container.settings.current().tools.let { saved = it; tools = it } }

    val save = tools?.let { current ->
        // This menu only flips tool switches now; the web and weather services live in the
        // Layanan menu. Their settings (and access/phone-use, owned by their own screens)
        // are taken from the persisted settings so saving here can never overwrite them.
        SaveAction(isDirty = current != saved, canSave = true) {
            scope.launch {
                container.settings.updateTools { persisted ->
                    current.copy(
                        web = persisted.web,
                        weather = persisted.weather,
                        access = persisted.access,
                        phoneUse = persisted.phoneUse,
                    )
                }
                saved = current
                onBack()
            }
        }
    }

    val folds = rememberSectionFolds(*ToolCategory.entries.map { it.name }.toTypedArray())
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val anchors = remember { SectionAnchors() }
    val scroll = rememberScrollState()
    val spyThreshold = with(LocalDensity.current) { SPY_OFFSET.toPx() }
    val currentGroup by remember { derivedStateOf { anchors.selected(scroll, spyThreshold) } }
    val mcpStates by container.mcp.states.collectAsStateWithLifecycle()
    val allTools = remember(mcpStates) { container.tools.all }

    Box(Modifier.fillMaxSize()) {
    SettingsScaffold(
        title = stringResource(R.string.settings_tools),
        onBack = onBack,
        save = save,
        actions = {
            IconButton(onClick = { searching = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(MaterialSymbols.Rounded.Search, contentDescription = stringResource(R.string.tools_search_hint))
            }
        },
    ) { padding ->
        val current = tools ?: return@SettingsScaffold
        Column(Modifier.fillMaxSize().padding(padding)) {
            ToolJumpBar(anchors.groups, currentGroup, onSelect = { group -> scope.launch { anchors.scrollTo(group, scroll) } })
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(anchors.viewport())
                    .verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                ToolPermissionGroups(
                    tools = allTools,
                    permissionOf = { container.tools.permission(it, current) },
                    onChange = { tool, permission -> tools = current.withPermission(tool.spec.name, permission) },
                    folds = folds,
                    sectionModifier = { category -> anchors.anchor(category) },
                )
            }
        }
    }

    SearchOverlay(
        visible = searching,
        query = query,
        onQueryChange = { query = it },
        placeholder = stringResource(R.string.tools_search_hint),
        onClose = {
            searching = false
            query = ""
        },
    ) {
        val current = tools ?: return@SearchOverlay
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            ToolPermissionGroups(
                tools = allTools,
                permissionOf = { container.tools.permission(it, current) },
                onChange = { tool, permission -> tools = current.withPermission(tool.spec.name, permission) },
                folds = folds,
                query = query,
            )
        }
    }
    }
}

private val SPY_OFFSET = 96.dp
