package io.github.robin19666.zapretmanager.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.core.Ports
import io.github.robin19666.zapretmanager.remote.RemoteVpn
import io.github.robin19666.zapretmanager.remote.RemoteVpnProfile
import io.github.robin19666.zapretmanager.remote.RemoteVpnStore
import io.github.robin19666.zapretmanager.remote.SingBoxConfig
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.toast
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.stringResource

/**
 * «Свой VPN»: импорт VLESS/Reality, Trojan, Shadowsocks, VMess, Hysteria2,
 * подписки и QR. Трафик выбранных сервисов уходит в remote outbound, остальной —
 * в byedpi. Один VpnService, второй VPN не поднимается.
 */
@Composable
fun RemoteVpnScreen(vm: ZmViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val profiles = remember(settings.remoteVpnProfiles) {
        RemoteVpnStore.profiles(settings.remoteVpnProfiles)
    }
    val available = remember { RemoteVpn.available(context) }
    val portUp = remember(settings.remoteVpnEnabled) {
        Ports.isListening(SingBoxConfig.LISTEN_PORT)
    }
    var link by remember { mutableStateOf("") }
    var subscription by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun addLink(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val profile = RemoteVpnProfile.parseLink(text)
        if (profile == null) {
            context.toast(context.getString(R.string.vpn_bad_link))
            return
        }
        val added = vm.addRemoteLink(text)
        if (added != null) {
            context.toast(context.getString(R.string.vpn_profile_added, added.name))
            link = ""
        } else {
            context.toast(context.getString(R.string.vpn_bad_link))
        }
    }

    fun importSubscription() {
        val url = subscription.trim()
        if (url.isEmpty() || busy) return
        busy = true
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 12_000
                        setRequestProperty("User-Agent", "ZapretManager-Android")
                    }
                    try {
                        connection.inputStream.bufferedReader().use { it.readText() }
                    } finally {
                        connection.disconnect()
                    }
                }.getOrNull()
            }
            val parsed = text?.let { RemoteVpnProfile.parseSubscription(it) }.orEmpty()
            val added = vm.addRemoteProfiles(parsed)
            busy = false
            context.toast(
                if (added > 0) {
                    context.getString(R.string.vpn_subscription_added, added)
                } else {
                    context.getString(R.string.vpn_subscription_empty)
                },
            )
        }
    }

    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ScanContract(),
    ) { result ->
        result.contents?.let { addLink(it) }
    }

    val selected = remember(settings.remoteVpnServices) {
        settings.remoteVpnServices.split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 16.dp + LocalTopBarInset.current,
            bottom = 16.dp + LocalNavBarInset.current,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.set_back),
                        tint = ZmColors.textSecondary,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.vpn_title), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        stringResource(R.string.vpn_sub),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        item {
            ZmCard {
                SwitchRow(
                    title = stringResource(R.string.vpn_enable),
                    subtitle = stringResource(R.string.vpn_enable_sub),
                    checked = settings.remoteVpnEnabled,
                    enabled = available && profiles.isNotEmpty(),
                    onCheckedChange = { vm.setRemoteVpnEnabled(it) },
                )
                Text(
                    when {
                        !available -> stringResource(R.string.vpn_unavailable_abi)
                        profiles.isEmpty() -> stringResource(R.string.vpn_no_profiles)
                        portUp -> stringResource(R.string.vpn_status_up)
                        settings.remoteVpnEnabled -> stringResource(R.string.vpn_status_off)
                        else -> stringResource(R.string.vpn_status_disabled)
                    },
                    fontSize = 11.sp,
                    color = if (portUp) ZmColors.accent else ZmColors.textSecondary,
                )
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.vpn_add))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text(stringResource(R.string.vpn_link)) },
                    placeholder = { Text("vless://… / trojan://… / ss://…", fontSize = 10.sp) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        stringResource(R.string.vpn_add_action),
                        modifier = Modifier.weight(1f),
                        enabled = link.isNotBlank(),
                    ) { addLink(link) }
                    GhostButton(
                        stringResource(R.string.vpn_qr),
                        modifier = Modifier.weight(1f),
                    ) {
                        scanLauncher.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt(context.getString(R.string.vpn_qr_prompt))
                                .setBeepEnabled(false)
                                .setOrientationLocked(false),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = subscription,
                    onValueChange = { subscription = it },
                    label = { Text(stringResource(R.string.vpn_subscription)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Spacer(Modifier.height(6.dp))
                GhostButton(
                    stringResource(R.string.vpn_subscription_import),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = subscription.isNotBlank() && !busy,
                ) { importSubscription() }
            }
        }

        if (profiles.isNotEmpty()) {
            item {
                ZmCard {
                    SectionTitle(stringResource(R.string.vpn_profiles, profiles.size))
                    profiles.forEach { profile ->
                        val active = settings.remoteVpnActiveId == profile.id ||
                            (settings.remoteVpnActiveId.isBlank() && profile == profiles.first())
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.setRemoteActive(profile.id) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (active) ZmColors.accent else ZmColors.divider,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    profile.name,
                                    fontSize = 13.sp,
                                    color = if (active) ZmColors.accent else ZmColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(profile.summary, fontSize = 10.sp, color = ZmColors.textSecondary)
                            }
                            IconButton(onClick = { vm.removeRemoteProfile(profile.id) }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.vpn_delete),
                                    tint = ZmColors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.vpn_route))
                Text(
                    stringResource(R.string.vpn_route_hint),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                SwitchRow(
                    title = stringResource(R.string.vpn_all_traffic),
                    subtitle = stringResource(R.string.vpn_all_traffic_sub),
                    checked = settings.remoteVpnAllTraffic,
                    onCheckedChange = { vm.setRemoteAllTraffic(it) },
                )
                if (!settings.remoteVpnAllTraffic) {
                    ChipFlow {
                        (PerDomain.services.map { it.id to it.title } +
                            PerDomain.extraLists.map { it.id to it.title }).forEach { (id, title) ->
                            FilterChip(
                                selected = id in selected,
                                onClick = {
                                    val next = selected.toMutableSet()
                                    if (id in next) next.remove(id) else next.add(id)
                                    vm.setRemoteServices(next.joinToString(","))
                                },
                                label = { Text(title, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ZmColors.accent.copy(alpha = 0.18f),
                                    selectedLabelColor = ZmColors.accent,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    var domains by remember(settings.remoteVpnDomains) {
                        mutableStateOf(settings.remoteVpnDomains)
                    }
                    OutlinedTextField(
                        value = domains,
                        onValueChange = { domains = it },
                        label = { Text(stringResource(R.string.vpn_custom_domains)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ZmColors.accent,
                            unfocusedBorderColor = ZmColors.divider,
                        ),
                    )
                    Spacer(Modifier.height(6.dp))
                    GhostButton(
                        stringResource(R.string.vpn_save_domains),
                        modifier = Modifier.fillMaxWidth(),
                    ) { vm.setRemoteDomains(domains.trim()) }
                }
                Spacer(Modifier.height(8.dp))
                SwitchRow(
                    title = stringResource(R.string.vpn_balance),
                    subtitle = stringResource(R.string.vpn_balance_sub),
                    checked = settings.remoteVpnBalance,
                    enabled = profiles.size > 1,
                    onCheckedChange = { vm.setRemoteBalance(it) },
                )
                SwitchRow(
                    title = stringResource(R.string.vpn_allow_insecure),
                    subtitle = stringResource(R.string.vpn_allow_insecure_sub),
                    checked = settings.remoteVpnAllowInsecure,
                    onCheckedChange = { vm.setRemoteAllowInsecure(it) },
                )
            }
        }

        item {
            Text(
                stringResource(R.string.vpn_security_note),
                fontSize = 10.sp,
                color = ZmColors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
