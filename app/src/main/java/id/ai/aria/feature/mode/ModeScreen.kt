package id.ai.aria.feature.mode

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Chat
import com.composables.icons.materialsymbols.rounded.Chevron_right
import com.composables.icons.materialsymbols.rounded.Extension
import com.composables.icons.materialsymbols.rounded.Groups
import com.composables.icons.materialsymbols.rounded.Refresh
import com.composables.icons.materialsymbols.rounded.Terminal
import com.composables.icons.materialsymbols.rounded.Tips_and_updates
import com.composables.icons.materialsymbols.rounded.Touch_app
import id.ai.aria.R
import id.ai.aria.data.settings.ChatMode
import id.ai.aria.feature.settings.CardGroup
import id.ai.aria.feature.settings.CardGroupScope
import id.ai.aria.feature.settings.SectionCaption
import id.ai.aria.feature.settings.SettingCard
import id.ai.aria.feature.settings.SwitchCard
import id.ai.aria.feature.settings.settingsPage
import id.ai.aria.ui.components.SectionHeader
import id.ai.aria.ui.components.SettingsScaffold
import id.ai.aria.ui.components.appViewModel

@Composable
fun ModeScreen(onBack: () -> Unit, onRetakeSurvey: () -> Unit, onRetakeOnboarding: () -> Unit) {
    val viewModel = appViewModel { ModeViewModel(it.mode, it.settings) }
    val mode by viewModel.mode.collectAsStateWithLifecycle()

    SettingsScaffold(stringResource(R.string.settings_mode), onBack) { padding ->
        val current = mode ?: return@SettingsScaffold
        Column(Modifier.settingsPage(padding)) {
            SectionCaption(stringResource(R.string.mode_hint))
            CardGroup {
                ChatMode.entries.forEach { mode ->
                    card(mode) { shape ->
                        SettingCard(
                            icon = mode.icon,
                            title = stringResource(mode.titleRes),
                            summary = stringResource(mode.summaryRes),
                            shape = shape,
                            selected = current.effectiveDefaultMode == mode,
                            onClick = { viewModel.update { it.with(mode, phoneControl = it.phoneControl) } },
                        )
                    }
                }
            }
            SectionHeader(stringResource(R.string.mode_switches))
            CardGroup {
                switchCard(MaterialSymbols.Rounded.Touch_app, R.string.mode_phone_control, R.string.mode_phone_control_summary, current.phoneControl) { flag ->
                    viewModel.update { it.copy(phoneControl = flag) }
                }
                switchCard(MaterialSymbols.Rounded.Terminal, R.string.mode_shell_and_files, R.string.mode_shell_and_files_summary, current.shellAndFiles) { flag ->
                    viewModel.update { it.copy(shellAndFiles = flag) }
                }
                switchCard(MaterialSymbols.Rounded.Extension, R.string.mode_mcp, R.string.mode_mcp_summary, current.mcp) { flag ->
                    viewModel.update { it.copy(mcp = flag) }
                }
                switchCard(MaterialSymbols.Rounded.Groups, R.string.mode_multiple_agents, R.string.mode_multiple_agents_summary, current.multipleAgents) { flag ->
                    viewModel.update { it.copy(multipleAgents = flag) }
                }
            }
            CardGroup(Modifier.padding(top = RETAKE_TOP)) {
                card { shape ->
                    SettingCard(
                        icon = MaterialSymbols.Rounded.Tips_and_updates,
                        title = stringResource(R.string.mode_retake),
                        summary = stringResource(R.string.mode_retake_summary),
                        shape = shape,
                        onClick = onRetakeSurvey,
                        trailing = { Icon(MaterialSymbols.Rounded.Chevron_right, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
                card { shape ->
                    SettingCard(
                        icon = MaterialSymbols.Rounded.Refresh,
                        title = stringResource(R.string.mode_onboarding),
                        summary = stringResource(R.string.mode_onboarding_summary),
                        shape = shape,
                        onClick = onRetakeOnboarding,
                        trailing = { Icon(MaterialSymbols.Rounded.Chevron_right, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
        }
    }
}

private fun CardGroupScope.switchCard(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes summary: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    card(title) { shape ->
        SwitchCard(
            icon = icon,
            title = stringResource(title),
            summary = stringResource(summary),
            checked = checked,
            onCheckedChange = onChange,
            shape = shape,
        )
    }
}

/**
 * Daily/Coding picker for one chat or agent; [selected] null is the explicit "Default" choice
 * (follow the agent / global default), so an unset mode stays distinguishable from Daily.
 */
@Composable
fun ModeChoiceRow(selected: ChatMode?, onSelect: (ChatMode?) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.mode_default)) })
        ChatMode.entries.forEach { mode ->
            FilterChip(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                label = { Text(stringResource(mode.titleRes)) },
                leadingIcon = { Icon(mode.icon, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
    }
}

val ChatMode.icon: ImageVector
    get() = when (this) {
        ChatMode.DAILY -> MaterialSymbols.Rounded.Chat
        ChatMode.CODING -> MaterialSymbols.Rounded.Terminal
    }

@get:StringRes
val ChatMode.titleRes: Int
    get() = when (this) {
        ChatMode.DAILY -> R.string.mode_daily
        ChatMode.CODING -> R.string.mode_coding
    }

@get:StringRes
val ChatMode.summaryRes: Int
    get() = when (this) {
        ChatMode.DAILY -> R.string.mode_daily_summary
        ChatMode.CODING -> R.string.mode_coding_summary
    }

private val RETAKE_TOP = 16.dp
