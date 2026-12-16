package io.github.robin19666.zapretmanager.ui.screens

import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.robin19666.zapretmanager.byedpi.Strategies
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.NetworkProfile
import io.github.robin19666.zapretmanager.core.NetworkProfiles
import io.github.robin19666.zapretmanager.core.NetworkSnapshot
import io.github.robin19666.zapretmanager.core.NetworkVpnMode
import io.github.robin19666.zapretmanager.core.NetworkVpnModePolicy
import io.github.robin19666.zapretmanager.core.NetworkWatcher
import io.github.robin19666.zapretmanager.core.Settings
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.toast
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

@Composable
fun NetworkProfilesScreen(vm: ZmViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settings by vm.settings.collectAsState()
    var snapshot by remember { mutableStateOf(NetworkInfo.current(context)) }
    var profiles by remember { mutableStateOf(NetworkProfiles.all(context)) }
    var pickerFor by remember { mutableStateOf<NetworkProfile?>(null) }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        snapshot = NetworkInfo.current(context)
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        context.toast(
            if (fine) resources.getString(R.string.np_ssid_ok) else resources.getString(R.string.np_ssid_limited),
        )
    }

    fun refresh() {
        snapshot = NetworkInfo.current(context)
        profiles = NetworkProfiles.all(context)
    }

    fun addCurrent() {
        if (snapshot.kind == NetworkSnapshot.KIND_NONE) {
            context.toast(resources.getString(R.string.np_no_active_network))
            return
        }
        val current = Settings.current()
        NetworkProfiles.upsert(
            context,
            NetworkProfiles.newProfile(
                snapshot = snapshot,
                strategyId = current.strategyId,
                customArgs = current.customArgs,
                tgPort = current.tgPort,
                tgRoute = current.tgRoute,
                tgMaskingDomain = current.tgMaskingDomain,
                vpnMode = NetworkVpnModePolicy.fromSettings(current).key,
            ),
        )
        refresh()
        context.toast(resources.getString(R.string.np_created, snapshot.label))
    }

    val matched = remember(profiles, snapshot) { NetworkProfiles.match(profiles, snapshot) }
    val weakKey = snapshot.matchKey.contains(":gw:") || snapshot.matchKey == "wifi:*"

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.set_back), tint = ZmColors.textSecondary)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.np_title), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        stringResource(R.string.np_sub),
                        fontSize = 12.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.np_current))
                Text(snapshot.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    when (snapshot.kind) {
                        NetworkSnapshot.KIND_WIFI -> stringResource(R.string.np_wifi, snapshot.matchKey)
                        NetworkSnapshot.KIND_MOBILE -> stringResource(R.string.np_mobile, snapshot.matchKey)
                        else -> stringResource(R.string.np_no_network)
                    },
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (matched != null) {
                        stringResource(
                            R.string.np_profile_match,
                            matched.label,
                            Strategies.resolve(context, matched.strategyId).title,
                        )
                    } else {
                        stringResource(R.string.np_profile_none)
                    },
                    fontSize = 11.sp,
                    color = if (matched != null) ZmColors.accent else ZmColors.textSecondary,
                )
                if (matched != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(
                            R.string.np_vpn_mode_value,
                            vpnModeLabel(NetworkVpnMode.from(matched.vpnMode)),
                        ),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                }
                if (weakKey) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.np_weak_key),
                        fontSize = 10.sp,
                        color = ZmColors.warn,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(stringResource(R.string.np_add), modifier = Modifier.weight(1f)) { addCurrent() }
                    GhostButton(stringResource(R.string.np_refresh), modifier = Modifier.width(120.dp)) { refresh() }
                }
                if (weakKey && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Spacer(Modifier.height(6.dp))
                    GhostButton(stringResource(R.string.np_allow_ssid), modifier = Modifier.fillMaxWidth()) {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                            )
                        )
                    }
                }
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.np_autoswitch))
                SwitchRow(
                    title = stringResource(R.string.np_autoswitch_title),
                    subtitle = stringResource(R.string.np_autoswitch_sub),
                    checked = settings.networkAutoSwitch,
                    onCheckedChange = { enabled ->
                        vm.updateSettings { it.copy(networkAutoSwitch = enabled) }
                        if (enabled) NetworkWatcher.start(context) else NetworkWatcher.stop()
                    },
                )
                Text(
                    stringResource(R.string.np_delay),
                    fontSize = 12.sp,
                    color = ZmColors.textSecondary,
                )
                ChipFlow {
                    listOf(3, 8, 15, 30).forEach { seconds ->
                        FilterChip(
                            selected = settings.wifiLossDelaySec == seconds,
                            onClick = { vm.updateSettings { it.copy(wifiLossDelaySec = seconds) } },
                            label = { Text(stringResource(R.string.np_seconds, seconds), fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ZmColors.accent.copy(alpha = 0.18f),
                                selectedLabelColor = ZmColors.accent,
                            ),
                        )
                    }
                }
                Text(
                    stringResource(R.string.np_delay_hint),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        item { SectionTitle(stringResource(R.string.np_list, profiles.size)) }

        if (profiles.isEmpty()) {
            item {
                ZmCard {
                    Text(
                        stringResource(R.string.np_empty),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        items(profiles, key = { it.id }) { profile ->
            ZmCard(modifier = Modifier.clickable { pickerFor = profile }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(profile.label, fontSize = 14.sp)
                        Text(
                            if (profile.matchKey == "*") {
                                stringResource(R.string.np_fallback_key)
                            } else {
                                profile.matchKey
                            },
                            fontSize = 10.sp,
                            color = ZmColors.textSecondary,
                        )
                        Text(
                            Strategies.resolve(context, profile.strategyId).title,
                            fontSize = 11.sp,
                            color = ZmColors.accent,
                        )
                        Text(
                            stringResource(
                                R.string.np_vpn_mode_value,
                                vpnModeLabel(NetworkVpnMode.from(profile.vpnMode)),
                            ),
                            fontSize = 11.sp,
                            color = ZmColors.textSecondary,
                        )
                    }
                    GhostButton(stringResource(R.string.np_edit), modifier = Modifier.width(120.dp)) { pickerFor = profile }
                }
            }
        }
    }

    pickerFor?.let { profile ->
        StrategyPickerDialog(
            title = profile.label,
            selectedId = profile.strategyId,
            selectedCustomArgs = profile.customArgs,
            selectedVpnMode = profile.vpnMode,
            onDismiss = { pickerFor = null },
            onPick = { strategyId ->
                // Выбор готовой стратегии должен снимать свои аргументы: иначе
                // они приоритетнее, и профиль продолжал бы работать на старых args.
                NetworkProfiles.upsert(
                    context,
                    profile.copy(strategyId = strategyId, customArgs = ""),
                )
                pickerFor = null
                refresh()
            },
            onPickVpn = { mode ->
                val updated = profile.copy(vpnMode = mode.key)
                NetworkProfiles.upsert(context, updated)
                NetworkWatcher.applyVpnModeNow(context, updated)
                pickerFor = updated
                refresh()
            },
            onMakeFallback = {
                NetworkProfiles.upsert(
                    context,
                    profile.copy(matchKey = "*", kind = NetworkSnapshot.KIND_DEFAULT, label = resources.getString(R.string.np_fallback_suffix, profile.label)),
                )
                pickerFor = null
                refresh()
            },
            onDelete = {
                NetworkProfiles.delete(context, profile.id)
                pickerFor = null
                refresh()
            },
        )
    }
}

@Composable
private fun vpnModeLabel(mode: NetworkVpnMode): String = stringResource(
    when (mode) {
        NetworkVpnMode.KEEP -> R.string.np_vpn_mode_keep
        NetworkVpnMode.OFF -> R.string.np_vpn_mode_off
        NetworkVpnMode.AUTO -> R.string.np_vpn_mode_auto
        NetworkVpnMode.SPLIT -> R.string.np_vpn_mode_split
        NetworkVpnMode.ALL -> R.string.np_vpn_mode_all
        NetworkVpnMode.PER_CONNECTION -> R.string.np_vpn_mode_per_connection
    },
)

@Composable
private fun StrategyPickerDialog(
    title: String,
    selectedId: String,
    selectedCustomArgs: String,
    selectedVpnMode: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onPickVpn: (NetworkVpnMode) -> Unit,
    onMakeFallback: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val strategies = remember { Strategies.all(context) }
    val listState = rememberLazyListState()
    var vpnMenu by remember { mutableStateOf(false) }
    val selectedIndex = remember(strategies, selectedId) {
        strategies.indexOfFirst { it.id == selectedId }
    }
    // Открыли профиль — сразу показываем строку, которая сейчас выбрана,
    // а не начало списка из 80 стратегий.
    LaunchedEffect(selectedId, strategies) {
        if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .background(ZmColors.surface, MaterialTheme.shapes.large)
                .padding(16.dp),
        ) {
            if (io.github.robin19666.zapretmanager.ui.theme.LocalNewYear.current) {
                io.github.robin19666.zapretmanager.ui.NewYearGarland(compact = true)
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.np_pick_strategy), fontSize = 11.sp, color = ZmColors.textSecondary)
            if (selectedCustomArgs.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.np_custom_active, selectedCustomArgs),
                    fontSize = 10.sp,
                    color = ZmColors.warn,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.np_vpn_mode),
                fontSize = 12.sp,
                color = ZmColors.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            Box {
                GhostButton(
                    stringResource(
                        R.string.np_vpn_mode_value,
                        vpnModeLabel(NetworkVpnMode.from(selectedVpnMode)),
                    ),
                ) { vpnMenu = true }
                DropdownMenu(
                    expanded = vpnMenu,
                    onDismissRequest = { vpnMenu = false },
                ) {
                    NetworkVpnMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(vpnModeLabel(mode), fontSize = 12.sp) },
                            onClick = {
                                vpnMenu = false
                                onPickVpn(mode)
                            },
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.np_vpn_mode_hint),
                fontSize = 10.sp,
                color = ZmColors.textSecondary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier.heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(strategies, key = { _, strategy -> strategy.id }) { _, strategy ->
                    val selected = strategy.id == selectedId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (selected) ZmColors.accent.copy(alpha = 0.10f) else ZmColors.surface,
                                RoundedCornerShape(12.dp),
                            )
                            .border(
                                1.dp,
                                if (selected) ZmColors.accent else ZmColors.divider,
                                RoundedCornerShape(12.dp),
                            )
                            .clickable { onPick(strategy.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                strategy.title,
                                fontSize = 13.sp,
                                color = if (selected) ZmColors.accent else ZmColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                strategy.args,
                                fontSize = 9.sp,
                                color = ZmColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (selected) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = stringResource(R.string.np_current_strategy),
                                tint = ZmColors.accent,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(stringResource(R.string.np_fallback), modifier = Modifier.weight(1f)) { onMakeFallback() }
                GhostButton(stringResource(R.string.np_delete), modifier = Modifier.weight(1f)) { onDelete() }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.np_cancel), modifier = Modifier.fillMaxWidth()) { onDismiss() }
        }
    }
}
