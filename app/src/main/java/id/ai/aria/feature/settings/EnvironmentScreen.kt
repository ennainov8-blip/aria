package id.ai.aria.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Adb
import com.composables.icons.materialsymbols.rounded.Content_copy
import com.composables.icons.materialsymbols.rounded.Shield_lock
import com.composables.icons.materialsymbols.rounded.Smartphone
import com.composables.icons.materialsymbols.rounded.Terminal
import id.ai.aria.R
import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.system.shell.AccessStatus
import id.ai.aria.system.shell.TermuxShell
import id.ai.aria.ui.components.FoldableHeader
import id.ai.aria.ui.components.SectionFolds
import id.ai.aria.ui.components.SettingsScaffold
import id.ai.aria.ui.components.appViewModel
import id.ai.aria.ui.components.copyText
import id.ai.aria.ui.components.rememberSectionFolds
import kotlinx.coroutines.launch

@Composable
fun EnvironmentScreen(onBack: () -> Unit) {
    val viewModel = appViewModel { DeviceAccessViewModel(it.appContext, it.settings, it.shellAccess, it.deviceFiles, it.phoneControl, it.health) }
    val shellMode by viewModel.shellMode.collectAsStateWithLifecycle()
    val environmentPermissions by viewModel.environmentPermissions.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val checkingRoot by viewModel.checkingRoot.collectAsStateWithLifecycle()
    val installingLinux by viewModel.installingLinux.collectAsStateWithLifecycle()
    val linuxError by viewModel.linuxError.collectAsStateWithLifecycle()
    val actionFor = rememberPermissionActions(refresh = viewModel::refresh, requestShizuku = viewModel::requestShizukuPermission, checkRoot = viewModel::checkRoot, installLinux = viewModel::installLinux)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    val folds = rememberSectionFolds(*EnvironmentSection.entries.map { it.name }.toTypedArray())

    SettingsScaffold(stringResource(R.string.settings_environment), onBack) { padding ->
        val shell = shellMode ?: return@SettingsScaffold
        EnvironmentContent(
            state = EnvironmentState(shell, permissions, checkingRoot, installingLinux, linuxError, environmentPermissions),
            folds = folds,
            actionFor = actionFor,
            onSelectShell = viewModel::selectShell,
            onEnvironmentPermission = viewModel::setEnvironmentPermission,
            padding = padding,
        )
    }
}

internal enum class EnvironmentSection { SHELL, PERMISSIONS }

internal data class EnvironmentState(
    val shell: ShellMode,
    val statuses: Map<DevicePermission, AccessStatus>,
    val checkingRoot: Boolean,
    val installingLinux: Boolean = false,
    val linuxError: String? = null,
    val environmentPermissions: Map<ShellMode, ToolPermission> = emptyMap(),
) {
    fun statusOf(permission: DevicePermission?): AccessStatus = permission?.let { statuses[it] } ?: AccessStatus.READY
}

@Composable
internal fun EnvironmentContent(
    state: EnvironmentState,
    folds: SectionFolds,
    actionFor: (DevicePermission, AccessStatus) -> PermissionAction?,
    onSelectShell: (ShellMode) -> Unit,
    onEnvironmentPermission: (ShellMode, ToolPermission?) -> Unit = { _, _ -> },
    padding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        val shellOpen = folds.isOpen(EnvironmentSection.SHELL.name)
        item(key = "header-shell") {
            FoldableHeader(
                title = stringResource(R.string.access_section_shell),
                expanded = shellOpen,
                onToggle = { folds.toggle(EnvironmentSection.SHELL.name) },
                summary = stringResource(state.shell.title),
                modifier = Modifier.animateItem(),
            )
        }
        if (shellOpen) {
            item(key = "caption-shell") { SectionCaption(R.string.access_shell_hint, Modifier.animateItem()) }
            ShellMode.entries.forEachIndexed { index, mode ->
                item(key = "shell-${mode.name}") {
                    val needed = mode.requiredPermission()
                    val status = state.statusOf(needed)
                    ChoiceCard(
                        presentation = mode.presentation,
                        selected = state.shell == mode,
                        status = status.takeIf { needed != null },
                        action = needed?.let { actionFor(it, status) },
                        isBusy = (needed == DevicePermission.ROOT && state.checkingRoot) || (needed == DevicePermission.LINUX && state.installingLinux),
                        shape = ListItemDefaults.segmentedShapes(index, ShellMode.entries.size).shape,
                        onSelect = { onSelectShell(mode) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            state.linuxError?.let { error ->
                item(key = "linux-error") {
                    Text(
                        stringResource(R.string.access_linux_failed, error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 12.dp, start = 16.dp, end = 16.dp).animateItem(),
                    )
                }
            }
            if (state.shell == ShellMode.TERMUX && state.statusOf(DevicePermission.TERMUX) == AccessStatus.READY) {
                item(key = "termux-note") { TermuxNote(Modifier.padding(top = 12.dp).animateItem()) }
            }
        }

        val permissionsOpen = folds.isOpen(EnvironmentSection.PERMISSIONS.name)
        item(key = "header-environment-permissions") {
            FoldableHeader(
                title = stringResource(R.string.access_section_environment_permissions),
                expanded = permissionsOpen,
                onToggle = { folds.toggle(EnvironmentSection.PERMISSIONS.name) },
                modifier = Modifier.animateItem(),
            )
        }
        if (permissionsOpen) {
            item(key = "caption-environment-permissions") {
                SectionCaption(R.string.access_environment_permissions_hint, Modifier.animateItem())
            }
            ShellMode.entries.forEachIndexed { index, mode ->
                item(key = "environment-permission-${mode.name}") {
                    SettingCard(
                        icon = mode.presentation.icon,
                        title = stringResource(mode.presentation.title),
                        shape = ListItemDefaults.segmentedShapes(index, ShellMode.entries.size).shape,
                        modifier = Modifier.animateItem(),
                        below = {
                            ChoicePill(
                                choices = ENVIRONMENT_PERMISSION_CHOICES,
                                selected = state.environmentPermissions[mode],
                                onSelect = { onEnvironmentPermission(mode, it) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                    )
                }
            }
        }
    }
}

private val ENVIRONMENT_PERMISSION_CHOICES: List<Choice<ToolPermission?>> = listOf(
    Choice(null, R.string.tools_permission_default),
    Choice(ToolPermission.ASK, R.string.tools_permission_ask),
    Choice(ToolPermission.AUTO, R.string.tools_permission_auto),
    Choice(ToolPermission.OFF, R.string.tools_permission_off),
)

@Composable
private fun TermuxNote(modifier: Modifier = Modifier) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.access_setup_termux_ready), style = MaterialTheme.typography.bodyMedium)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                    Text(
                        TermuxShell.ENABLE_EXTERNAL_APPS,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    )
                    IconButton(onClick = { scope.launch { clipboard.copyText(TermuxShell.ENABLE_EXTERNAL_APPS) } }) {
                        Icon(MaterialSymbols.Rounded.Content_copy, contentDescription = stringResource(R.string.chat_copy))
                    }
                }
            }
        }
    }
}

private val ShellMode.presentation: Presentation
    get() = when (this) {
        ShellMode.SANDBOX -> Presentation(R.string.access_mode_sandbox, R.string.access_mode_sandbox_summary, MaterialSymbols.Rounded.Smartphone)
        ShellMode.LINUX -> Presentation(R.string.access_mode_linux, R.string.access_mode_linux_summary, MaterialSymbols.Rounded.Terminal)
        ShellMode.TERMUX -> Presentation(R.string.access_mode_termux, R.string.access_mode_termux_summary, MaterialSymbols.Rounded.Terminal)
        ShellMode.SHIZUKU -> Presentation(R.string.access_mode_shizuku, R.string.access_mode_shizuku_summary, MaterialSymbols.Rounded.Adb)
        ShellMode.ROOT -> Presentation(R.string.access_mode_root, R.string.access_shell_root_summary, MaterialSymbols.Rounded.Shield_lock)
    }

@get:StringRes
internal val ShellMode.title: Int
    get() = presentation.title
