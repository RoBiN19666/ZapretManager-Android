package io.github.robin19666.zapretmanager.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.robin19666.zapretmanager.BuildConfig
import io.github.robin19666.zapretmanager.core.ComponentInfo
import io.github.robin19666.zapretmanager.core.ComponentStatus
import io.github.robin19666.zapretmanager.core.UpdateManager
import io.github.robin19666.zapretmanager.core.UpdateUiState
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.MarkdownText
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmProgressBar
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.openUrl
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

@Composable
fun UpdatesScreen(
    vm: ZmViewModel,
    state: UpdateUiState,
    modifier: Modifier = Modifier,
    /**
     * Заголовок экрана. В «Ещё» это строка с кнопкой «назад», и она должна
     * прокручиваться вместе со списком и получать тот же верхний отступ, что и
     * заголовки остальных подразделов. Раньше заголовок стоял в отдельной
     * Column до списка — без отступа под шторкой и с лишним отступом под ним.
     */
    header: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var permissionEpoch by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionEpoch++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val canInstall = remember(permissionEpoch) { UpdateManager.canInstall(context) }
    val updateSettings by vm.settings.collectAsState()
    var showNotes by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) {
            item { header() }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.upd_app))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Zapret Manager ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "versionCode ${BuildConfig.VERSION_CODE} · ${BuildConfig.SELF_REPO}",
                            fontSize = 11.sp,
                            color = ZmColors.textSecondary,
                        )
                    }
                    GhostButton("GitHub", modifier = Modifier.width(100.dp)) {
                        context.openUrl("https://github.com/${BuildConfig.SELF_REPO}/releases")
                    }
                }

                val update = state.appUpdate
                Spacer(Modifier.height(10.dp))
                if (update == null) {
                    Text(
                        if (state.checking) stringResource(R.string.upd_checking_releases) else stringResource(R.string.upd_none),
                        fontSize = 12.sp,
                        color = ZmColors.textSecondary,
                    )
                } else {
                    HorizontalDivider(color = ZmColors.divider)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.upd_available, update.version),
                        color = ZmColors.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (!canInstall) {
                        Text(
                            stringResource(R.string.upd_need_install_perm),
                            fontSize = 12.sp,
                            color = ZmColors.warn,
                        )
                        Spacer(Modifier.height(6.dp))
                        PrimaryButton(stringResource(R.string.upd_allow_install), modifier = Modifier.fillMaxWidth()) {
                            runCatching { context.startActivity(UpdateManager.installPermissionIntent(context)) }
                        }
                    } else {
                        PrimaryButton(
                            text = when {
                                state.updating -> stringResource(R.string.upd_downloading)
                                state.downloaded -> stringResource(R.string.upd_install)
                                else -> stringResource(R.string.upd_download_install)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !state.updating,
                        ) {
                            // APK уже в кэше — сразу установщик, без повторной загрузки.
                            if (state.downloaded) vm.installAppUpdate() else vm.downloadAppUpdate()
                        }
                        if (state.downloaded) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.upd_apk_cached),
                                fontSize = 11.sp,
                                color = ZmColors.textSecondary,
                            )
                        }
                    }
                    if (state.progress >= 0f) {
                        Spacer(Modifier.height(8.dp))
                        ZmProgressBar(
                            progress = state.progress,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(state.progressText, fontSize = 11.sp, color = ZmColors.textSecondary)
                    }
                    // Описание свёрнуто, чтобы кнопки установки были на виду:
                    // длинный патчноут раскрывается отдельно и прокручивается.
                    if (update.notes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        GhostButton(
                            text = if (showNotes) stringResource(R.string.upd_hide_notes) else stringResource(R.string.upd_whats_new),
                            modifier = Modifier.fillMaxWidth(),
                        ) { showNotes = !showNotes }
                        if (showNotes) {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                MarkdownText(update.notes.take(6000))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.message.contains("Подтвердите установку")) {
                            stringResource(R.string.upd_confirm_install)
                        } else {
                            stringResource(R.string.upd_after_install)
                        },
                        fontSize = 10.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        item {
            ZmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(stringResource(R.string.upd_components), modifier = Modifier.weight(1f))
                    Text(
                        if (state.lastCheck > 0) stringResource(R.string.upd_checked) else "",
                        fontSize = 10.sp,
                        color = ZmColors.textSecondary,
                    )
                }
                if (state.components.isEmpty()) {
                    Text(stringResource(R.string.upd_press_check), fontSize = 12.sp, color = ZmColors.textSecondary)
                }
                state.components.forEachIndexed { index, component ->
                    if (index > 0) HorizontalDivider(color = ZmColors.divider, modifier = Modifier.padding(vertical = 8.dp))
                    ComponentRow(component, state.updating) { vm.updateComponent(component.id) }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        text = if (state.checking) stringResource(R.string.upd_checking) else stringResource(R.string.upd_check),
                        modifier = Modifier.weight(1f),
                        enabled = !state.checking && !state.updating,
                    ) { vm.refreshUpdates() }
                    GhostButton(
                        text = stringResource(R.string.upd_update),
                        modifier = Modifier.weight(1f),
                        enabled = !state.checking && !state.updating,
                    ) { vm.updateEverything() }
                }
            }
        }

        if (state.message.isNotBlank() && !state.installerOpen) {
            item {
                Text(
                    state.message,
                    fontSize = 12.sp,
                    color = if (state.message.startsWith(resources.getString(R.string.upd_error_prefix))) {
                        ZmColors.error
                    } else {
                        ZmColors.textSecondary
                    },
                )
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.upd_auto))
                SwitchRow(
                    title = stringResource(R.string.upd_check_on_start),
                    subtitle = stringResource(R.string.upd_check_on_start_sub),
                    checked = updateSettings.checkUpdatesOnStart,
                    onCheckedChange = { value -> vm.updateSettings { it.copy(checkUpdatesOnStart = value) } },
                )
                SwitchRow(
                    title = stringResource(R.string.upd_auto_components),
                    subtitle = stringResource(R.string.upd_auto_components_sub),
                    checked = updateSettings.autoUpdateComponents,
                    onCheckedChange = { value -> vm.updateSettings { it.copy(autoUpdateComponents = value) } },
                )
            }
        }

        item {
            ZmCard {
                Text(stringResource(R.string.upd_how), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.upd_how_text),
                    fontSize = 12.sp,
                    color = ZmColors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun ComponentRow(component: ComponentInfo, busy: Boolean, onUpdate: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(component.title, style = MaterialTheme.typography.bodyMedium)
            Text(component.description, fontSize = 11.sp, color = ZmColors.textSecondary)
            val versionText = buildString {
                append(resources.getString(R.string.upd_installed_version, component.localVersion))
                if (!component.remoteVersion.isNullOrBlank()) {
                    append(resources.getString(R.string.upd_available_version, component.remoteVersion))
                }
            }
            Text(versionText, fontSize = 10.sp, color = ZmColors.textSecondary)
            if (component.note.isNotBlank()) {
                Text(component.note, fontSize = 10.sp, color = ZmColors.accent)
            }
        }
        when {
            component.builtin -> Text(stringResource(R.string.upd_builtin), fontSize = 11.sp, color = ZmColors.textSecondary)
            component.status == ComponentStatus.UPDATE_AVAILABLE -> PrimaryButton(
                text = stringResource(R.string.upd_update),
                modifier = Modifier.width(104.dp),
                enabled = !busy,
            ) { onUpdate() }
            component.status == ComponentStatus.UP_TO_DATE -> Text(
                stringResource(R.string.upd_up_to_date),
                fontSize = 11.sp,
                color = ZmColors.accent,
            )
            component.status == ComponentStatus.ERROR -> Text(
                stringResource(R.string.upd_error),
                fontSize = 11.sp,
                color = ZmColors.error,
            )
            else -> Text("—", fontSize = 11.sp, color = ZmColors.textSecondary)
        }
    }
}