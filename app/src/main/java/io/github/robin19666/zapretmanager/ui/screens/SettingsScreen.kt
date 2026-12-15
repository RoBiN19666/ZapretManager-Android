package io.github.robin19666.zapretmanager.ui.screens

import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.robin19666.zapretmanager.BuildConfig
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.byedpi.Native
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Power
import io.github.robin19666.zapretmanager.core.SplitMode
import io.github.robin19666.zapretmanager.core.UpdateManager
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.KeyValueRow
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.copyToClipboard
import io.github.robin19666.zapretmanager.ui.openUrl
import io.github.robin19666.zapretmanager.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import io.github.robin19666.zapretmanager.core.LogExport
import io.github.robin19666.zapretmanager.core.Schedule
import io.github.robin19666.zapretmanager.ui.screens.settings.AutostartCard
import io.github.robin19666.zapretmanager.ui.screens.settings.AppearanceCard
import androidx.compose.ui.res.stringResource

private data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.ImageBitmap? = null,
)

private const val SEC_LOOK = "look"
private const val SEC_AUTOSTART = "autostart"
private const val SEC_TUNNEL = "tunnel"
private const val SEC_POWER = "power"
private const val SEC_DATA = "data"
private const val SEC_NETWORK = "network"
private const val SEC_UPDATES = "updates"
private const val SEC_DIAG = "diag"
private const val SEC_ABOUT = "about"

@Composable
private fun sectionTitle(section: String?): String = when (section) {
    SEC_LOOK -> stringResource(R.string.section_look)
    SEC_AUTOSTART -> stringResource(R.string.section_autostart)
    SEC_TUNNEL -> stringResource(R.string.section_tunnel)
    SEC_POWER -> stringResource(R.string.section_power)
    SEC_DATA -> stringResource(R.string.section_data)
    SEC_NETWORK -> stringResource(R.string.section_network)
    SEC_UPDATES -> stringResource(R.string.section_updates)
    SEC_DIAG -> stringResource(R.string.section_diag)
    SEC_ABOUT -> stringResource(R.string.section_about)
    else -> stringResource(R.string.settings_title)
}

@Composable
fun SettingsScreen(
    vm: ZmViewModel,
    settings: AppSettings,
    updates: io.github.robin19666.zapretmanager.core.UpdateUiState = io.github.robin19666.zapretmanager.core.UpdateUiState(),
    section: String? = null,
    onSectionChange: (String?) -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenLists: () -> Unit = {},
    onOpenSiteCheck: () -> Unit = {},
    onOpenNetwork: () -> Unit = {},
    onOpenHosts: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(enabled = section != null) { onSectionChange(null) }
    val logs by io.github.robin19666.zapretmanager.core.LogBus.lines.collectAsState()
    var dns by rememberSaveable(settings.vpnDns) { mutableStateOf(settings.vpnDns) }
    var showPicker by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var backupMessage by remember { mutableStateOf("") }
    var backupBusy by remember { mutableStateOf(false) }
    var storageData by remember { mutableLongStateOf(0L) }
    var storageCache by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        val sizes = withContext(Dispatchers.IO) {
            io.github.robin19666.zapretmanager.core.Cleanup.dataSize(context) to
                io.github.robin19666.zapretmanager.core.Cleanup.cacheSize(context)
        }
        storageData = sizes.first
        storageCache = sizes.second
    }

    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            backupBusy = true
            scope.launch {
                val report = io.github.robin19666.zapretmanager.core.Backup.import(context, uri)
                backupMessage = report.summary + resources.getString(R.string.set_restart_hint)
                backupBusy = false
            }
        }
    }

    LaunchedEffect(showPicker) {
        if (showPicker && apps.isEmpty()) {
            apps = withContext(Dispatchers.IO) { loadLaunchableApps(context.packageManager) }
        }
    }

    // Разрешения выдаются в системных экранах; при возврате в приложение
    // состав композиции не меняется, поэтому обновляем проверки по ON_RESUME.
    var permissionEpoch by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionEpoch++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val vpnGranted = remember(permissionEpoch) { DpiEngine.prepareIntent(context) == null }
    val canInstall = remember(permissionEpoch) { UpdateManager.canInstall(context) }

    if (section == null) {
        SettingsHub(onOpen = onSectionChange)
        return
    }

    // «Обновления» — это не две галочки, а целый экран: версия приложения,
    // компоненты и кнопки проверки. Заголовок передаём внутрь списка, чтобы
    // он получал тот же верхний отступ, что и заголовки остальных подразделов.
    if (section == SEC_UPDATES) {
        UpdatesScreen(
            vm = vm,
            state = updates,
            header = { SettingsPageHeader(sectionTitle(SEC_UPDATES)) { onSectionChange(null) } },
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SettingsPageHeader(sectionTitle(section)) { onSectionChange(null) } }

        if (section == SEC_LOOK) {
        item { AppearanceCard(settings, vm) }
        }

        if (section == SEC_AUTOSTART) {
        item { AutostartCard(settings, vm) }
        }

        if (section == SEC_TUNNEL) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_tunnel))
                SwitchRow(
                    title = stringResource(R.string.set_ipv6_title),
                    subtitle = stringResource(R.string.set_ipv6_sub),
                    checked = settings.vpnIpv6,
                    onCheckedChange = { value -> vm.updateSettings { it.copy(vpnIpv6 = value) } },
                )
                OutlinedTextField(
                    value = dns,
                    onValueChange = { dns = it },
                    label = { Text(stringResource(R.string.set_dns_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                PrimaryButton(stringResource(R.string.set_dns_save), modifier = Modifier.fillMaxWidth()) {
                    vm.updateSettings { it.copy(vpnDns = dns.trim()) }
                    context.toast(resources.getString(R.string.set_dns_saved))
                }

                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.set_split_title), fontSize = 12.sp, color = ZmColors.textSecondary)
                ChipFlow {
                    listOf(
                        SplitMode.ALL to stringResource(R.string.set_split_all),
                        SplitMode.EXCLUDE to stringResource(R.string.set_split_black),
                        SplitMode.INCLUDE to stringResource(R.string.set_split_white),
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.splitMode == mode,
                            onClick = {
                                if (mode == SplitMode.INCLUDE && settings.splitApps.isEmpty()) {
                                    val base = io.github.robin19666.zapretmanager.core.BaseApps
                                        .installed(context).toSet()
                                    vm.updateSettings { it.copy(splitMode = mode, splitApps = base) }
                                    context.toast(
                                        if (base.isEmpty()) {
                                            resources.getString(R.string.set_base_missing)
                                        } else {
                                            resources.getString(R.string.set_base_added, base.size)
                                        },
                                    )
                                } else {
                                    vm.updateSettings { it.copy(splitMode = mode) }
                                }
                            },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ZmColors.accent.copy(alpha = 0.18f),
                                selectedLabelColor = ZmColors.accent,
                            ),
                        )
                    }
                }
                Text(
                    when (settings.splitMode) {
                        SplitMode.EXCLUDE -> stringResource(R.string.set_split_black_hint)
                        SplitMode.INCLUDE -> stringResource(R.string.set_split_white_hint)
                        else -> stringResource(R.string.set_split_all_hint)
                    },
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (settings.splitMode != SplitMode.ALL) {
                    Spacer(Modifier.height(8.dp))
                    GhostButton(
                        text = stringResource(R.string.set_pick_apps, settings.splitApps.size),
                        modifier = Modifier.fillMaxWidth(),
                    ) { showPicker = true }
                    Spacer(Modifier.height(6.dp))
                    GhostButton(stringResource(R.string.set_add_base), modifier = Modifier.fillMaxWidth()) {
                        val before = settings.splitApps.size
                        val withBase = io.github.robin19666.zapretmanager.core.BaseApps
                            .withBase(context, settings.splitApps)
                        vm.updateSettings { it.copy(splitApps = withBase) }
                        context.toast(resources.getString(R.string.set_apps_added, withBase.size - before))
                    }
                    if (settings.splitMode == SplitMode.INCLUDE && settings.splitApps.isEmpty()) {
                        Text(
                            stringResource(R.string.set_white_empty),
                            fontSize = 10.sp,
                            color = ZmColors.warn,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        }

        if (section == SEC_POWER) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_power))
                val ignoring = Power.isIgnoring(context)
                KeyValueRow(
                    stringResource(R.string.set_battery_mode),
                    Power.statusText(context),
                )
                Text(
                    Power.vendorHint(context),
                    fontSize = 11.sp,
                    color = ZmColors.warn,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                GhostButton(
                    text = if (ignoring) stringResource(R.string.set_open_battery) else stringResource(R.string.set_allow_background),
                    modifier = Modifier.fillMaxWidth(),
                ) { Power.openPowerSettings(context) }
                Spacer(Modifier.height(6.dp))
                GhostButton(
                    stringResource(R.string.set_open_autostart),
                    modifier = Modifier.fillMaxWidth(),
                ) { Power.openAutostartSettings(context) }
                Spacer(Modifier.height(6.dp))
                GhostButton(
                    stringResource(R.string.set_app_settings),
                    modifier = Modifier.fillMaxWidth(),
                ) { Power.openAppSettings(context) }
                Text(
                    stringResource(R.string.set_power_hint),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        }

        if (section == SEC_DATA) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_storage))
                Text(
                    stringResource(
                        R.string.set_storage_sizes,
                        io.github.robin19666.zapretmanager.core.Versions.humanBytes(storageData),
                        io.github.robin19666.zapretmanager.core.Versions.humanBytes(storageCache),
                    ),
                    fontSize = 12.sp,
                )
                Text(
                    stringResource(R.string.set_storage_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.set_clear_cache), modifier = Modifier.fillMaxWidth()) {
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) {
                            io.github.robin19666.zapretmanager.core.Cleanup.clearDownloads(context)
                        }
                        val sizes = withContext(Dispatchers.IO) {
                            io.github.robin19666.zapretmanager.core.Cleanup.dataSize(context) to
                                io.github.robin19666.zapretmanager.core.Cleanup.cacheSize(context)
                        }
                        storageData = sizes.first
                        storageCache = sizes.second
                        context.toast(
                            resources.getString(
                                R.string.set_freed,
                                io.github.robin19666.zapretmanager.core.Versions.humanBytes(freed),
                            ),
                        )
                    }
                }
            }
        }
        }

        if (section == SEC_DATA) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_backup))
                Text(
                    stringResource(R.string.set_backup_note),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(stringResource(R.string.set_export), modifier = Modifier.weight(1f), enabled = !backupBusy) {
                        scope.launch {
                            backupBusy = true
                            runCatching {
                                val file = io.github.robin19666.zapretmanager.core.Backup.export(context)
                                val uri = androidx.core.content.FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file,
                                )
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(
                                    Intent.createChooser(intent, resources.getString(R.string.set_save_backup))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                                backupMessage = resources.getString(R.string.set_backup_ready, file.name)
                            }.onFailure { backupMessage = resources.getString(R.string.set_backup_failed, it.message) }
                            backupBusy = false
                        }
                    }
                    GhostButton(stringResource(R.string.set_import), modifier = Modifier.weight(1f), enabled = !backupBusy) {
                        importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    }
                }
                if (backupMessage.isNotBlank()) {
                    Text(backupMessage, fontSize = 11.sp, color = ZmColors.textSecondary, modifier = Modifier.padding(top = 6.dp))
                }
                Text(
                    stringResource(R.string.set_downgrade_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        }

        if (section == SEC_NETWORK) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_sitecheck))
                Text(
                    stringResource(R.string.set_sitecheck_note),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.set_check_site), modifier = Modifier.fillMaxWidth()) {
                    onOpenSiteCheck()
                }
            }
        }
        }

        if (section == SEC_NETWORK) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_profiles))
                Text(
                    stringResource(R.string.set_profiles_note),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.set_setup_profiles), modifier = Modifier.fillMaxWidth()) {
                    onOpenNetwork()
                }
            }
        }
        }

        if (section == SEC_NETWORK) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_domains))
                Text(
                    io.github.robin19666.zapretmanager.core.Hosts.summary(context),
                    fontSize = 12.sp,
                )
                Text(
                    stringResource(R.string.set_domains_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.set_setup_domains), modifier = Modifier.fillMaxWidth()) { onOpenHosts() }
            }
        }
        }

        if (section == SEC_TUNNEL) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_watchdog))
                SwitchRow(
                    title = stringResource(R.string.set_watchdog_title),
                    subtitle = stringResource(R.string.set_watchdog_sub),
                    checked = settings.watchdogEnabled,
                    onCheckedChange = { value ->
                        vm.updateSettings { it.copy(watchdogEnabled = value) }
                        if (value) io.github.robin19666.zapretmanager.core.Watchdog.start(context)
                        else io.github.robin19666.zapretmanager.core.Watchdog.stop()
                    },
                )
            }
        }
        }

        if (section == SEC_NETWORK) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_site_lists))
                Text(
                    stringResource(R.string.set_site_lists_note),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.set_open_lists), modifier = Modifier.fillMaxWidth()) {
                    onOpenLists()
                }
            }
        }
        }

        if (section == SEC_DIAG) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_diag))
                PrimaryButton(stringResource(R.string.set_full_diag), modifier = Modifier.fillMaxWidth()) {
                    onOpenDiagnostics()
                }
                Spacer(Modifier.height(10.dp))
                KeyValueRow(
                    stringResource(R.string.set_vpn_perm),
                    if (vpnGranted) stringResource(R.string.set_granted) else stringResource(R.string.set_denied),
                )
                KeyValueRow(
                    stringResource(R.string.set_apk_install),
                    if (canInstall) stringResource(R.string.set_allowed) else stringResource(R.string.set_forbidden),
                )
                KeyValueRow("Android", "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                KeyValueRow("ABI", Build.SUPPORTED_ABIS.joinToString(", "))
                KeyValueRow(
                    stringResource(R.string.set_engine_byedpi),
                    if (Native.ensureLoaded()) stringResource(R.string.set_loaded) else (Native.unavailableReason() ?: stringResource(R.string.set_none)),
                )
                KeyValueRow(stringResource(R.string.set_engine_tg), stringResource(R.string.set_tg_process))
                KeyValueRow(stringResource(R.string.set_version), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(stringResource(R.string.set_check_again), modifier = Modifier.weight(1f)) {
                        if (!vpnGranted) {
                            val intent = DpiEngine.prepareIntent(context)
                            if (intent != null) {
                                runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            }
                        }
                        if (!canInstall) {
                            runCatching { context.startActivity(UpdateManager.installPermissionIntent(context)) }
                        }
                    }
                    GhostButton(stringResource(R.string.set_copy), modifier = Modifier.weight(1f)) {
                        context.copyToClipboard(resources.getString(R.string.set_log), LogBus.exportText())
                    }
                    GhostButton(stringResource(R.string.set_save_to_file), modifier = Modifier.weight(1f)) {
                        runCatching {
                            val file = LogExport.write(context)
                            context.startActivity(
                                Intent.createChooser(LogExport.shareIntent(context, file), resources.getString(R.string.set_log)),
                            )
                        }.onFailure {
                            LogBus.w("Журнал", resources.getString(R.string.set_save_failed, it.message))
                        }
                    }
                }
                if (!vpnGranted) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.set_vpn_hint),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        item {
            ZmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.set_log), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.clearLog() }) {
                        Icon(
                            Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.set_clear_log),
                            tint = ZmColors.textSecondary,
                        )
                    }
                    IconButton(onClick = {
                        val text = logs.takeLast(300).joinToString("\n") { "${it.tag}: ${it.message}" }
                        context.copyToClipboard(resources.getString(R.string.set_log), text)
                    }) {
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.set_copy_log),
                            tint = ZmColors.textSecondary,
                        )
                    }
                }
                if (logs.isEmpty()) {
                    Text(stringResource(R.string.set_empty), fontSize = 12.sp, color = ZmColors.textSecondary)
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .background(ZmColors.surfaceHigh, MaterialTheme.shapes.small)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    ) {
                        logs.takeLast(50).forEach { line ->
                            val color = when (line.level) {
                                io.github.robin19666.zapretmanager.core.LogLevel.ERROR -> ZmColors.error
                                io.github.robin19666.zapretmanager.core.LogLevel.WARN -> ZmColors.warn
                                else -> ZmColors.textPrimary
                            }
                            Text(
                                "${logTime(line.time)} ${line.tag}: ${line.message}",
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = color,
                                maxLines = 3,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        }

        if (section == SEC_ABOUT) {
        item {
            ZmCard {
                SectionTitle(stringResource(R.string.set_about))
                Image(
                    painter = painterResource(R.drawable.logo_wide),
                    contentDescription = "Zapret Manager",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentScale = ContentScale.Fit,
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.set_about_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.set_about_desc),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(stringResource(R.string.set_repo), modifier = Modifier.weight(1f)) {
                        context.openUrl("https://github.com/${BuildConfig.SELF_REPO}")
                    }
                    GhostButton(stringResource(R.string.set_releases), modifier = Modifier.weight(1f)) {
                        context.openUrl("https://github.com/${BuildConfig.SELF_REPO}/releases")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("ByeByeDPI", modifier = Modifier.weight(1f)) {
                        context.openUrl("https://github.com/${BuildConfig.BYEDPI_REPO}")
                    }
                    GhostButton("TG WS Proxy", modifier = Modifier.weight(1f)) {
                        context.openUrl("https://github.com/${BuildConfig.TGWS_REPO}")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.set_author),
                    fontSize = 12.sp,
                    color = ZmColors.textPrimary,
                )
                Text(
                    stringResource(R.string.set_support),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.set_bread), fontSize = 11.sp, color = ZmColors.textSecondary)
                }
                Row(
                    // Низ по одной линии: воробушек и ёлка стоят на «земле».
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    listOf(
                        "Boosty" to R.drawable.boosty,
                        "DonationAlerts" to R.drawable.donationalerts,
                    ).forEach { (label, icon) ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(
                                painter = painterResource(icon),
                                contentDescription = label,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clickable {
                                        context.openUrl(
                                            if (label == "Boosty") {
                                                "https://boosty.to/robin19666"
                                            } else {
                                                "https://www.donationalerts.com/r/robin19666"
                                            }
                                        )
                                    },
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            )
                            Text(label, fontSize = 8.sp, color = ZmColors.textSecondary)
                        }
                    }
                    // Воробушек занимает пустое место справа от кнопок доната,
                    // зимой рядом с ним стоит украшенная ёлочка.
                    io.github.robin19666.zapretmanager.ui.SparrowPecking()
                    if (io.github.robin19666.zapretmanager.ui.theme.LocalNewYear.current) {
                        io.github.robin19666.zapretmanager.ui.NewYearTree(
                            modifier = Modifier.size(width = 56.dp, height = 68.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.set_play_protect_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                GhostButton(stringResource(R.string.set_why_play), modifier = Modifier.fillMaxWidth()) {
                    context.openUrl(
                        "https://github.com/${BuildConfig.SELF_REPO}/blob/main/docs/PLAY_PROTECT.md"
                    )
                }
            }
        }
        }
    }

    if (showPicker) {
        AppPickerDialog(
            apps = apps,
            selected = settings.splitApps,
            onDismiss = { showPicker = false },
            onToggle = { packageName ->
                val next = settings.splitApps.toMutableSet()
                if (!next.add(packageName)) next.remove(packageName)
                vm.updateSettings { it.copy(splitApps = next) }
            },
        )
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<AppEntry>,
    selected: Set<String>,
    onDismiss: () -> Unit,
    onToggle: (String) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .background(ZmColors.surface, MaterialTheme.shapes.large)
                .padding(16.dp),
        ) {
            if (io.github.robin19666.zapretmanager.ui.theme.LocalNewYear.current) {
                io.github.robin19666.zapretmanager.ui.NewYearGarland(compact = true)
            }
            Text(stringResource(R.string.set_apps), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.set_selected_count, selected.size),
                fontSize = 11.sp,
                color = ZmColors.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            var query by remember { mutableStateOf("") }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.set_search_apps)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ZmColors.accent,
                    unfocusedBorderColor = ZmColors.divider,
                ),
            )
            Spacer(Modifier.height(6.dp))
            val filtered = apps.filter { app ->
                query.isBlank() ||
                    app.label.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)
            }
            if (apps.isEmpty()) {
                Text(stringResource(R.string.set_loading), fontSize = 12.sp, color = ZmColors.textSecondary)
            } else if (filtered.isEmpty()) {
                Text(stringResource(R.string.set_nothing_found), fontSize = 12.sp, color = ZmColors.textSecondary)
            }
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(filtered, key = { it.packageName }) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(app.packageName) }
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = app.packageName in selected,
                            onCheckedChange = { onToggle(app.packageName) },
                        )
                        if (app.icon != null) {
                            Image(
                                bitmap = app.icon,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(32.dp)
                                    .padding(end = 8.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(app.label, fontSize = 13.sp, maxLines = 1)
                            Text(app.packageName, fontSize = 10.sp, color = ZmColors.textSecondary, maxLines = 1)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            PrimaryButton(stringResource(R.string.set_done), modifier = Modifier.fillMaxWidth()) { onDismiss() }
        }
    }
}

private fun loadLaunchableApps(pm: android.content.pm.PackageManager): List<AppEntry> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .map { info ->
            val packageName = info.activityInfo.packageName
            val icon = runCatching {
                pm.getApplicationIcon(packageName).toBitmap().asImageBitmap()
            }.getOrNull()
            AppEntry(packageName, info.loadLabel(pm).toString(), icon)
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}

private fun logTime(ms: Long): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))

/** Палитра по градиенту: красный → жёлтый → зелёный → синий → розовый. */
@Composable
internal fun accentPalette(): List<Pair<Long, String>> = listOf(
    0xFFFF6B6B to stringResource(R.string.color_red),
    0xFFFF9F43 to stringResource(R.string.color_orange),
    0xFFFBBF24 to stringResource(R.string.color_amber),
    0xFF4ADE80 to stringResource(R.string.color_green),
    0xFF31D0AA to stringResource(R.string.color_teal),
    0xFF4C8DFF to stringResource(R.string.color_blue),
    0xFFA78BFA to stringResource(R.string.color_purple),
    0xFFF472B6 to stringResource(R.string.color_pink),
)

/** Меню «Ещё»: короткие подпункты, каждый открывает свою страницу настроек. */
@Composable
private fun SettingsHub(onOpen: (String) -> Unit) {
    val rows = listOf(
        Triple(SEC_LOOK, stringResource(R.string.section_look), stringResource(R.string.hub_look)),
        Triple(SEC_AUTOSTART, stringResource(R.string.section_autostart), stringResource(R.string.hub_autostart)),
        Triple(SEC_TUNNEL, stringResource(R.string.section_tunnel), stringResource(R.string.hub_tunnel)),
        Triple("vpn", stringResource(R.string.section_vpn), stringResource(R.string.hub_vpn)),
        Triple(SEC_POWER, stringResource(R.string.section_power), stringResource(R.string.hub_power)),
        Triple(SEC_DATA, stringResource(R.string.section_data), stringResource(R.string.hub_data)),
        Triple(SEC_NETWORK, stringResource(R.string.section_network), stringResource(R.string.hub_network)),
        Triple(SEC_UPDATES, stringResource(R.string.section_updates), stringResource(R.string.hub_updates)),
        Triple(SEC_DIAG, stringResource(R.string.section_diag), stringResource(R.string.hub_diag)),
        Triple(SEC_ABOUT, stringResource(R.string.section_about), stringResource(R.string.hub_about)),
    )
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                stringResource(R.string.set_more),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        items(rows, key = { it.first }) { row ->
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(
                targetValue = if (pressed) 0.98f else 1f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
                label = "hubRowScale",
            )
            val tint by animateColorAsState(
                targetValue = if (pressed) ZmColors.surfaceHigh else ZmColors.surface,
                animationSpec = tween(durationMillis = 120),
                label = "hubRowTint",
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(RoundedCornerShape(14.dp))
                    .background(tint)
                    .clickable(interactionSource = interaction, indication = null) { onOpen(row.first) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(row.second, style = MaterialTheme.typography.titleMedium)
                    Text(row.third, fontSize = 11.sp, color = ZmColors.textSecondary)
                }
                Text("›", fontSize = 20.sp, color = ZmColors.textSecondary)
            }
        }
    }
}

@Composable
private fun SettingsPageHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.set_back),
                tint = ZmColors.textSecondary,
            )
        }
        Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}

/** Строка с временем: по нажатию открывает системный выбор времени. */
