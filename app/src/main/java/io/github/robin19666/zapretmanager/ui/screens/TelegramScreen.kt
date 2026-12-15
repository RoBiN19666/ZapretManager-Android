package io.github.robin19666.zapretmanager.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.launch
import io.github.robin19666.zapretmanager.BuildConfig
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.Versions
import io.github.robin19666.zapretmanager.tgproxy.TgConfig
import io.github.robin19666.zapretmanager.tgproxy.TgSecret
import io.github.robin19666.zapretmanager.tgproxy.TgNative
import io.github.robin19666.zapretmanager.tgproxy.TgProxyController
import io.github.robin19666.zapretmanager.tgproxy.TgStatus
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.KeyValueRow
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.StatusDot
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.copyToClipboard
import io.github.robin19666.zapretmanager.ui.openUrl
import io.github.robin19666.zapretmanager.ui.toast
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.core.LogBus

@Composable
fun TelegramScreen(
    vm: ZmViewModel,
    status: TgStatus,
    settings: AppSettings,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var port by rememberSaveable(settings.tgPort) { mutableStateOf(settings.tgPort.toString()) }
    var domain by rememberSaveable(settings.tgMaskingDomain) { mutableStateOf(settings.tgMaskingDomain) }
    val routes = listOf(
        "cf_proxy_ws" to "Cloudflare Proxy",
        "direct_ws" to stringResource(R.string.tg_route_direct_ws),
        "tcp_fallback" to stringResource(R.string.tg_route_direct_tcp),
    )
    var route by rememberSaveable(settings.tgRoute) { mutableStateOf(settings.tgRoute) }
    val link = remember(settings.tgPort, settings.tgMaskingDomain, settings.tgSecret) {
        TgConfig.tgLink(settings.tgPort, TgConfig.ensureSecret(context), settings.tgMaskingDomain)
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.tg_title), style = MaterialTheme.typography.headlineSmall)
        }

        item {
            ZmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(status.phase)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (status.phase) {
                                EnginePhase.RUNNING -> stringResource(R.string.tg_phase_running)
                                EnginePhase.STARTING -> stringResource(R.string.tg_phase_starting)
                                EnginePhase.STOPPING -> stringResource(R.string.tg_phase_stopping)
                                EnginePhase.ERROR -> stringResource(R.string.tg_phase_error)
                                EnginePhase.STOPPED -> stringResource(R.string.tg_phase_stopped)
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            status.message.ifBlank { "127.0.0.1:${settings.tgPort}" },
                            fontSize = 12.sp,
                            color = ZmColors.textSecondary,
                        )
                    }
                    PrimaryButton(
                        text = if (status.running) stringResource(R.string.tg_stop) else stringResource(R.string.tg_start),
                        modifier = Modifier.width(110.dp),
                        enabled = !status.busy,
                    ) { TgProxyController.toggle() }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = ZmColors.divider)
                Spacer(Modifier.height(8.dp))
                KeyValueRow(stringResource(R.string.tg_runtime_status), status.runtimeStatus.ifBlank { "—" })
                KeyValueRow(stringResource(R.string.tg_outbound), status.outbound.ifBlank { TgConfig.routeLabel(settings.tgRoute) })
                KeyValueRow(stringResource(R.string.tg_received), Versions.humanBytes(status.bytesDown))
                KeyValueRow(stringResource(R.string.tg_sent), Versions.humanBytes(status.bytesUp))
                if (status.running && !status.routeReady) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(
                            R.string.tg_route_not_ready,
                            status.runtimeStatus.ifBlank { stringResource(R.string.tg_no_status) },
                        ),
                        color = ZmColors.warn,
                        fontSize = 12.sp,
                    )
                }
                if (status.lastError.isNotBlank()) {
                    Text(
                        stringResource(R.string.tg_runtime_error, status.lastError),
                        color = ZmColors.error,
                        fontSize = 11.sp,
                    )
                }
                if (status.phase == EnginePhase.ERROR && status.message.isNotBlank()) {
                    Text(status.message, color = ZmColors.error, fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))
                GhostButton(stringResource(R.string.tg_pick_route), modifier = Modifier.fillMaxWidth()) {
                    TgProxyController.restart()
                }
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.tg_connection))
                Text(
                    link,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(stringResource(R.string.tg_apply), modifier = Modifier.weight(1f)) { context.openUrl(link) }
                    GhostButton(stringResource(R.string.tg_copy), modifier = Modifier.weight(1f)) {
                        context.copyToClipboard("MTProto", link)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(stringResource(R.string.tg_link_tme), modifier = Modifier.weight(1f)) {
                        context.openUrl(TgConfig.tmeLink(settings.tgPort, TgConfig.ensureSecret(context), settings.tgMaskingDomain))
                    }
                    GhostButton("SOCKS5", modifier = Modifier.weight(1f)) {
                        context.openUrl(TgConfig.socksLink(settings.tgPort))
                    }
                }
                Spacer(Modifier.height(6.dp))
                GhostButton(stringResource(R.string.tg_regen), modifier = Modifier.fillMaxWidth()) {
                    val fresh = TgSecret.regenerate(context)
                    LogBus.i("Telegram", "Ключ перегенерирован: ${TgSecret.fingerprint(fresh)}")
                    if (status.running) TgProxyController.restart()
                    context.toast(resources.getString(R.string.tg_regen_done))
                }
                Text(
                    stringResource(R.string.tg_regen_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    stringResource(
                        R.string.tg_secret,
                        TgConfig.ensureSecret(context).take(8),
                        if (settings.tgMaskingDomain.isBlank()) {
                            stringResource(R.string.tg_format_dd)
                        } else {
                            stringResource(R.string.tg_format_ee)
                        },
                    ),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // Рантайм мог подняться со старым секретом (гонка процессов при
                // авто-восстановлении): тогда Telegram шлёт «не тот» секрет, и все
                // рукопожатия отклоняются, хотя прокси числится работающим.
                val appSecret = TgSecret.peek(context)
                val appFingerprint = if (appSecret != null) TgSecret.fingerprint(appSecret) else ""
                val mismatch = status.running &&
                    status.secretFingerprint.isNotEmpty() &&
                    appFingerprint.isNotEmpty() &&
                    status.secretFingerprint != appFingerprint
                if (mismatch) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.tg_secret_mismatch),
                        fontSize = 11.sp,
                        color = ZmColors.error,
                    )
                    Spacer(Modifier.height(6.dp))
                    GhostButton(stringResource(R.string.tg_restart_proxy), modifier = Modifier.fillMaxWidth()) {
                        TgProxyController.restart()
                    }
                }
            }
        }

        item {
            ZmCard {
                SectionTitle(stringResource(R.string.tg_params))
                OutlinedTextField(
                    value = port,
                    onValueChange = { value -> port = value.filter { it.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.tg_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.tg_route), fontSize = 12.sp, color = ZmColors.textSecondary)
                ChipFlow {
                    routes.forEach { (value, label) ->
                        FilterChip(
                            selected = route == value,
                            onClick = { route = value },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ZmColors.accent.copy(alpha = 0.18f),
                                selectedLabelColor = ZmColors.accent,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = domain,
                    onValueChange = { domain = it.trim() },
                    label = { Text(stringResource(R.string.tg_masking_domain)) },
                    placeholder = { Text(stringResource(R.string.tg_masking_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Text(
                    stringResource(R.string.tg_domain_note),
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(10.dp))
                PrimaryButton(stringResource(R.string.tg_save_restart), modifier = Modifier.fillMaxWidth()) {
                    val parsedPort = port.toIntOrNull()?.coerceIn(1024, 65535) ?: settings.tgPort
                    vm.updateSettings {
                        it.copy(tgPort = parsedPort, tgRoute = route, tgMaskingDomain = domain)
                    }
                    if (status.running) {
                        TgProxyController.stop()
                    }
                    context.toast(resources.getString(R.string.tg_saved))
                }
            }
        }

        item {
            ZmCard {
                SwitchRow(
                    title = stringResource(R.string.tg_autoapply_title),
                    subtitle = stringResource(R.string.tg_autoapply_sub),
                    checked = settings.tgAutoApply,
                    onCheckedChange = { value -> vm.updateSettings { it.copy(tgAutoApply = value) } },
                )
            }
        }

        item {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var portCheck by remember { mutableStateOf<io.github.robin19666.zapretmanager.core.SiteCheck?>(null) }
            var checking by remember { mutableStateOf(false) }
            ZmCard {
                SectionTitle(stringResource(R.string.tg_diagnostics))
                KeyValueRow(stringResource(R.string.tg_go_runtime), stringResource(R.string.tg_tg_process))
                KeyValueRow(stringResource(R.string.tg_port), "127.0.0.1:${settings.tgPort}")
                KeyValueRow(stringResource(R.string.tg_selected_route), status.parsed["selected_backend"].orEmpty().ifBlank { "—" })
                KeyValueRow(stringResource(R.string.tg_actual_route), status.parsed["actual_backend"].orEmpty().ifBlank { "—" })
                if (status.routeReason.isNotBlank()) {
                    KeyValueRow(stringResource(R.string.tg_reason), status.routeReason)
                }
                if (portCheck != null) {
                    Text(
                        stringResource(
                            R.string.tg_port_check,
                            if (portCheck!!.ok) {
                                stringResource(R.string.tg_port_open)
                            } else {
                                stringResource(R.string.tg_port_closed)
                            },
                            portCheck!!.detail,
                            portCheck!!.millis,
                        ),
                        fontSize = 11.sp,
                        color = if (portCheck!!.ok) ZmColors.accent else ZmColors.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(stringResource(R.string.tg_check_port), modifier = Modifier.weight(1f), enabled = !checking) {
                        checking = true
                        scope.launch {
                            portCheck = io.github.robin19666.zapretmanager.core.NetCheck.checkTgProxy(settings.tgPort)
                            checking = false
                        }
                    }
                    GhostButton(stringResource(R.string.tg_copy_report), modifier = Modifier.weight(1f)) {
                        val crash = io.github.robin19666.zapretmanager.core.CrashLog.read(context)
                            .orEmpty()
                            .take(600)
                        val trace = io.github.robin19666.zapretmanager.core.TgTrace.tail(context, 10)
                        context.copyToClipboard(resources.getString(R.string.tg_report_clip), tgReport(context, status, settings, crash, trace))
                    }
                }
                Text(
                    stringResource(R.string.tg_report_note),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        item {
            ZmCard {
                Text(stringResource(R.string.tg_how), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.tg_how_text),
                    fontSize = 12.sp,
                    color = ZmColors.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Column(Modifier.background(ZmColors.surfaceHigh, RoundedCornerShape(10.dp)).padding(10.dp)) {
                    Text(stringResource(R.string.tg_step1), fontSize = 11.sp)
                    Text(stringResource(R.string.tg_step2), fontSize = 11.sp)
                    Text(stringResource(R.string.tg_step3), fontSize = 11.sp)
                }
            }
        }
    }
}

/** Текстовый отчёт для issue: без секрета, но со всеми статусами рантайма. */
private fun tgReport(
    context: android.content.Context,
    status: TgStatus,
    settings: AppSettings,
    crash: String = "",
    trace: String = "",
): String = buildString {
    appendLine(context.getString(R.string.tg_report_title))
    appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    appendLine("android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
    appendLine("abis: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
    appendLine("port: ${settings.tgPort}")
    appendLine("route: ${settings.tgRoute}")
    appendLine("maskingDomain: ${settings.tgMaskingDomain.ifBlank { "-" }}")
    appendLine("phase: ${status.phase}")
    appendLine("message: ${status.message}")
    appendLine("runtime_status: ${status.runtimeStatus}")
    appendLine("outbound: ${status.outbound}")
    appendLine("route_reason: ${status.routeReason}")
    appendLine("last_error: ${status.lastError}")
    appendLine("secret_fingerprint_app: ${TgSecret.peek(context).let { if (it == null) "-" else TgSecret.fingerprint(it) }}")
    appendLine("secret_fingerprint_runtime: ${status.secretFingerprint.ifBlank { "-" }}")
    appendLine("native_process: :tg")
    if (trace.isNotBlank()) {
        appendLine("trace: $trace")
    }
    if (crash.isNotBlank()) {
        appendLine("last_crash:")
        appendLine(crash)
    }
    appendLine("status_raw: ${status.statusText}")
}