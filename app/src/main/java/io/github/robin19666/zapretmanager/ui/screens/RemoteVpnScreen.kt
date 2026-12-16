package io.github.robin19666.zapretmanager.ui.screens

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import io.github.robin19666.zapretmanager.remote.RemoteVpn
import io.github.robin19666.zapretmanager.remote.RemoteVpnPing
import io.github.robin19666.zapretmanager.remote.RemoteVpnPingStore
import io.github.robin19666.zapretmanager.remote.RemoteVpnProfile
import io.github.robin19666.zapretmanager.remote.RemoteVpnStore
import io.github.robin19666.zapretmanager.remote.RemoteVpnSubscription
import io.github.robin19666.zapretmanager.remote.RemoteVpnSubscriptionHeaders
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.copyToClipboard
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.toast
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.stringResource

private data class FetchedSubscription(
    val text: String,
    val title: String,
    val traffic: RemoteVpnSubscriptionHeaders.Traffic,
    val httpCode: Int,
    val contentType: String,
)

private data class ImportFailure(val message: String)

private const val MAX_SUBSCRIPTION_BYTES = 4 * 1024 * 1024
private const val MAX_SUBSCRIPTION_REDIRECTS = 5

private fun readLimited(input: InputStream, maxBytes: Int): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw IOException("Ответ подписки больше ${maxBytes / 1024 / 1024} МБ")
        output.write(buffer, 0, read)
    }
    return output.toString(Charsets.UTF_8.name())
}

private fun sanitizeSubscriptionError(message: String, url: String): String =
    message
        .replace(url, "<subscription>")
        .replace(Regex("https?://\\S+"), "<url>")
        .take(300)

private fun fetchSubscription(url: String, proxyPort: Int?): Any {
    var current = url.trim()
    var redirects = 0
    while (true) {
        val parsed = runCatching { URL(current) }.getOrNull()
            ?: return ImportFailure("Некорректная ссылка подписки")
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            return ImportFailure("Разрешены только HTTPS-ссылки подписки")
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (
                if (proxyPort != null) {
                    parsed.openConnection(
                        Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", proxyPort)),
                    )
                } else {
                    parsed.openConnection()
                }
                ) as? HttpURLConnection
                ?: return ImportFailure("Ссылка подписки должна быть HTTP(S)")
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "ZapretManager-Android")

            val code = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: return ImportFailure("Редирект подписки без Location")
                if (redirects >= MAX_SUBSCRIPTION_REDIRECTS) {
                    return ImportFailure("Слишком много редиректов подписки")
                }
                val next = runCatching { URL(parsed, location) }.getOrNull()
                    ?: return ImportFailure("Некорректный редирект подписки")
                if (!next.protocol.equals("https", ignoreCase = true)) {
                    return ImportFailure("Подписка перенаправляет на не-HTTPS")
                }
                redirects++
                current = next.toString()
                continue
            }
            if (code !in 200..299) {
                val route = if (proxyPort != null) " через SOCKS $proxyPort" else ""
                return ImportFailure("HTTP $code$route")
            }
            if (connection.contentLengthLong > MAX_SUBSCRIPTION_BYTES) {
                return ImportFailure("Ответ подписки слишком большой")
            }
            val text = connection.inputStream.use { readLimited(it, MAX_SUBSCRIPTION_BYTES) }
            return FetchedSubscription(
                text = text,
                title = RemoteVpnSubscriptionHeaders.title(connection.getHeaderField("profile-title")),
                traffic = RemoteVpnSubscriptionHeaders.traffic(
                    connection.getHeaderField("subscription-userinfo"),
                ),
                httpCode = code,
                contentType = contentType,
            )
        } catch (it: Exception) {
            val route = if (proxyPort != null) " (SOCKS $proxyPort)" else ""
            return ImportFailure(
                "${it.javaClass.simpleName}: ${sanitizeSubscriptionError(it.message.orEmpty(), current)}$route",
            )
        } finally {
            connection?.disconnect()
        }
    }
}

/**
 * «Свой VPN»: импорт VLESS/Reality, Trojan, Shadowsocks, VMess, Hysteria2,
 * подписки и QR. Трафик выбранных сервисов уходит в remote outbound, остальной —
 * в byedpi. Один VpnService, второй VPN не поднимается.
 */
@Composable
fun RemoteVpnScreen(vm: ZmViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val profiles = remember(settings.remoteVpnProfiles) {
        RemoteVpnStore.profiles(settings.remoteVpnProfiles)
    }
    val subscriptionInfo = remember(settings.remoteVpnSubscription) {
        RemoteVpnSubscription.fromJson(settings.remoteVpnSubscription)
    }
    val available = remember { RemoteVpn.available(context) }
    var portUp by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(settings.remoteVpnEnabled) {
        while (settings.remoteVpnEnabled) {
            portUp = Ports.isListening(RemoteVpn.currentPort(context))
            kotlinx.coroutines.delay(2_000)
        }
        portUp = false
    }
    var link by remember { mutableStateOf("") }
    var subscription by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<RemoteVpnProfile?>(null) }
    var renameText by remember { mutableStateOf("") }
    var pings by remember(settings.remoteVpnPings) {
        mutableStateOf(RemoteVpnPingStore.decode(settings.remoteVpnPings))
    }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var diagnostics by remember { mutableStateOf<String?>(null) }
    var diagnosing by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(true) }
    var subscriptionMenu by remember { mutableStateOf(false) }
    var renameSubscription by remember { mutableStateOf(false) }
    var renameSubscriptionText by remember { mutableStateOf("") }
    var deleteSubscription by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var textImport by remember { mutableStateOf(false) }
    var textImportBody by remember { mutableStateOf("") }

    fun addLinks(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val parsed = RemoteVpnProfile.parseLinks(text)
        if (parsed.isEmpty()) {
            context.toast(resources.getString(R.string.vpn_bad_link))
            return
        }
        val added = vm.addRemoteProfiles(parsed)
        if (added == 1) {
            context.toast(resources.getString(R.string.vpn_profile_added, parsed.first().name))
        } else if (added > 1) {
            context.toast(resources.getString(R.string.vpn_multiple_added, added))
        } else {
            context.toast(resources.getString(R.string.vpn_duplicate))
        }
        link = ""
    }

    fun ping(profile: RemoteVpnProfile) {
        scope.launch {
            val ms = withContext(Dispatchers.IO) {
                RemoteVpnPing.measure(context, settings, profile)
            }
            val value = ms ?: -1L
            pings = pings + (profile.id to value)
            vm.saveRemotePing(profile.id, value)
        }
    }

    fun importSubscription(target: String = subscription.trim()) {
        val url = target.trim()
        if (url.isEmpty() || busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val failures = ArrayList<String>()
                val tried = LinkedHashSet<Int?>()

                fun attempt(port: Int?): FetchedSubscription? {
                    if (!tried.add(port)) return null
                    val attemptResult = fetchSubscription(url, port)
                    if (attemptResult is FetchedSubscription) return attemptResult
                    val message = (attemptResult as ImportFailure).message
                    failures += message
                    LogBus.w(
                        "VPN",
                        "подписка${if (port != null) " через $port" else " напрямую"}: " +
                            message,
                    )
                    return null
                }

                // Собственный UID исключён из VPN, поэтому прямой запрос идёт
                // мимо туннеля. Если VPN включён, сначала пробуем его рабочий
                // порт: домен подписки часто недоступен на физической сети.
                val singboxPort = RemoteVpn.currentPort(context)
                if (Ports.isListening(singboxPort)) {
                    attempt(singboxPort)?.let { return@withContext it }
                }
                if (Ports.isListening(1080)) {
                    attempt(1080)?.let { return@withContext it }
                }
                attempt(null)?.let { return@withContext it }

                // VPN мог перезапуститься, пока шли предыдущие попытки.
                val retryPort = RemoteVpn.currentPort(context)
                if (Ports.isListening(retryPort)) {
                    attempt(retryPort)?.let { return@withContext it }
                }
                ImportFailure(
                    failures.distinct().joinToString("\n").ifBlank { "нет попыток" },
                )
            }
            busy = false
            val net = networkType(context)
            val fetched = result as? FetchedSubscription
            if (result is ImportFailure) {
                LogBus.e("VPN", "подписка ($net): ${result.message}")
                importError = "${result.message}\nСеть: $net"
                return@launch
            }
            val parsed = fetched?.text?.let { RemoteVpnProfile.parseSubscription(it) }.orEmpty()
            LogBus.i(
                "VPN",
                "подписка ($net): HTTP ${fetched?.httpCode}, ${fetched?.contentType}, " +
                    "${fetched?.text?.length ?: 0} символов, профилей ${parsed.size}",
            )
            if (parsed.isEmpty()) {
                val details = "HTTP ${fetched?.httpCode}, ${fetched?.text?.length ?: 0} символов, " +
                    "content-type: ${fetched?.contentType.orEmpty()}\nСеть: $net"
                importError = details
                return@launch
            }
            val name = fetched?.title?.takeIf { it.isNotBlank() }
                ?: runCatching { URL(url).host }.getOrNull().orEmpty()
            vm.applyRemoteSubscription(
                url = url,
                name = name,
                profiles = parsed,
                upload = fetched?.traffic?.upload ?: 0L,
                download = fetched?.traffic?.download ?: 0L,
                total = fetched?.traffic?.total ?: 0L,
                expireAt = fetched?.traffic?.expireAt ?: 0L,
            )
            subscription = ""
            context.toast(resources.getString(R.string.vpn_subscription_added, parsed.size))
        }
    }

    androidx.compose.runtime.LaunchedEffect(
        subscriptionInfo?.updatedAt,
        subscriptionInfo?.autoUpdate,
    ) {
        val info = subscriptionInfo ?: return@LaunchedEffect
        if (info.autoUpdate && info.url.isNotBlank() &&
            System.currentTimeMillis() - info.updatedAt > 12 * 60 * 60 * 1000L
        ) {
            importSubscription(info.url)
        }
    }

    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ScanContract(),
    ) { result ->
        result.contents?.let { addLinks(it) }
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
                SwitchRow(
                    title = stringResource(R.string.vpn_bottom_bar),
                    subtitle = stringResource(R.string.vpn_bottom_bar_sub),
                    checked = settings.showVpnInBottomBar,
                    onCheckedChange = { vm.setShowVpnInBottomBar(it) },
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
                Text(
                    stringResource(R.string.vpn_network_hint),
                    fontSize = 10.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(6.dp))
                GhostButton(
                    stringResource(R.string.vpn_diagnose),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = available && !diagnosing,
                ) {
                    if (!diagnosing) {
                        diagnosing = true
                        scope.launch {
                            diagnostics = withContext(Dispatchers.IO) {
                                RemoteVpn.diagnostics(context, settings)
                            }
                            diagnosing = false
                        }
                    }
                }
            }
        }

        if (profiles.isNotEmpty()) {
            item {
                ZmCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { expanded = !expanded }) {
                            Icon(
                                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = stringResource(
                                    if (expanded) R.string.vpn_collapse else R.string.vpn_expand,
                                ),
                                tint = ZmColors.textSecondary,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                subscriptionInfo?.name?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.vpn_my_profiles),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (subscriptionInfo != null) {
                                    formatDate(subscriptionInfo.updatedAt) + " · " +
                                        stringResource(R.string.vpn_profiles, profiles.size)
                                } else {
                                    stringResource(R.string.vpn_profiles, profiles.size)
                                },
                                fontSize = 10.sp,
                                color = ZmColors.textSecondary,
                            )
                        }
                        if (subscriptionInfo != null) {
                            IconButton(
                                onClick = { importSubscription(subscriptionInfo.url) },
                                enabled = !busy,
                            ) {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.vpn_subscription_import),
                                    tint = ZmColors.textSecondary,
                                )
                            }
                        }
                        IconButton(onClick = { profiles.forEach { ping(it) } }) {
                            Icon(
                                Icons.Rounded.Speed,
                                contentDescription = stringResource(R.string.vpn_ping_all),
                                tint = ZmColors.textSecondary,
                            )
                        }
                        if (subscriptionInfo != null) {
                            Box {
                                IconButton(onClick = { subscriptionMenu = true }) {
                                    Icon(
                                        Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.vpn_subscription_menu),
                                        tint = ZmColors.textSecondary,
                                    )
                                }
                                DropdownMenu(
                                    expanded = subscriptionMenu,
                                    onDismissRequest = { subscriptionMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_rename_subscription)) },
                                        onClick = {
                                            subscriptionMenu = false
                                            renameSubscriptionText = subscriptionInfo.name
                                            renameSubscription = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_delete_subscription)) },
                                        onClick = {
                                            subscriptionMenu = false
                                            deleteSubscription = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                    subscriptionInfo?.let { info ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.vpn_traffic),
                                fontSize = 10.sp,
                                color = ZmColors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${RemoteVpnSubscriptionHeaders.formatBytes(info.used)} / " +
                                    if (info.hasTraffic) {
                                        RemoteVpnSubscriptionHeaders.formatBytes(info.total)
                                    } else {
                                        "∞"
                                    },
                                fontSize = 10.sp,
                                color = ZmColors.textSecondary,
                            )
                        }
                        if (info.hasTraffic) {
                            val fraction = (info.used.toFloat() / info.total.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                                    .height(5.dp),
                                color = ZmColors.accent,
                                trackColor = ZmColors.divider.copy(alpha = 0.4f),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.vpn_auto_update, 12),
                                fontSize = 10.sp,
                                color = ZmColors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = info.autoUpdate,
                                onCheckedChange = { vm.setRemoteSubscriptionAutoUpdate(it) },
                            )
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = ZmColors.divider.copy(alpha = 0.45f),
                    )
                    if (expanded) {
                    profiles.forEachIndexed { index, profile ->
                        val active = settings.remoteVpnActiveId == profile.id ||
                            (settings.remoteVpnActiveId.isBlank() && profile == profiles.first())
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (active) {
                                        Modifier.background(
                                            ZmColors.accent.copy(alpha = 0.09f),
                                            RoundedCornerShape(12.dp),
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { vm.setRemoteActive(profile.id) }
                                .padding(vertical = 7.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(
                                        if (active) ZmColors.accent.copy(alpha = 0.18f)
                                        else ZmColors.textSecondary.copy(alpha = 0.13f),
                                        RoundedCornerShape(11.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Public,
                                    contentDescription = null,
                                    tint = if (active) ZmColors.accent else ZmColors.textSecondary,
                                    modifier = Modifier.size(23.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        profile.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ZmColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (active) {
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = ZmColors.accent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                                Text(
                                    profileLabel(profile),
                                    fontSize = 10.sp,
                                    color = ZmColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!profile.supportedBySingBox) {
                                    Text(
                                        stringResource(R.string.vpn_unsupported),
                                        fontSize = 10.sp,
                                        color = ZmColors.warn,
                                    )
                                }
                            }
                            pings[profile.id]?.let { ms ->
                                Text(
                                    if (ms < 0) "—" else stringResource(R.string.vpn_ping_result, ms),
                                    fontSize = 10.sp,
                                    color = if (ms < 0) ZmColors.textSecondary else ZmColors.accent,
                                )
                            }
                            Box {
                                IconButton(onClick = { menuFor = profile.id }) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = ZmColors.textSecondary,
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuFor == profile.id,
                                    onDismissRequest = { menuFor = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_ping)) },
                                        onClick = {
                                            menuFor = null
                                            ping(profile)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_rename)) },
                                        onClick = {
                                            menuFor = null
                                            renameTarget = profile
                                            renameText = profile.name
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_make_active)) },
                                        enabled = profile.supportedBySingBox,
                                        onClick = {
                                            menuFor = null
                                            vm.setRemoteActive(profile.id)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vpn_delete)) },
                                        onClick = {
                                            menuFor = null
                                            vm.removeRemoteProfile(profile.id)
                                        },
                                    )
                                }
                            }
                        }
                        if (index != profiles.lastIndex) {
                            HorizontalDivider(
                                color = ZmColors.divider.copy(alpha = 0.25f),
                                modifier = Modifier.padding(start = 54.dp),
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
                SwitchRow(
                    title = stringResource(R.string.vpn_auto),
                    subtitle = stringResource(R.string.vpn_auto_sub),
                    checked = settings.remoteVpnAuto,
                    enabled = !settings.remoteVpnAllTraffic,
                    onCheckedChange = { vm.setRemoteAuto(it) },
                )
                if (settings.remoteVpnAuto && !settings.remoteVpnAllTraffic) {
                    Text(
                        stringResource(R.string.vpn_auto_hint),
                        fontSize = 10.sp,
                        color = ZmColors.textSecondary,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp),
                    )
                }
                SwitchRow(
                    title = stringResource(R.string.vpn_per_connection),
                    subtitle = stringResource(R.string.vpn_per_connection_sub),
                    checked = settings.remoteVpnPerConnection,
                    enabled = !settings.remoteVpnAllTraffic,
                    onCheckedChange = { vm.setRemotePerConnection(it) },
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
                var remoteDns by remember(settings.remoteVpnDns) {
                    mutableStateOf(settings.remoteVpnDns)
                }
                OutlinedTextField(
                    value = remoteDns,
                    onValueChange = { remoteDns = it },
                    label = { Text(stringResource(R.string.vpn_dns)) },
                    placeholder = {
                        Text(stringResource(R.string.vpn_dns_hint), fontSize = 10.sp)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZmColors.accent,
                        unfocusedBorderColor = ZmColors.divider,
                    ),
                )
                Spacer(Modifier.height(6.dp))
                GhostButton(
                    stringResource(R.string.vpn_dns_save),
                    modifier = Modifier.fillMaxWidth(),
                ) { vm.setRemoteDns(remoteDns.trim()) }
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
            ZmCard {
                SectionTitle(stringResource(R.string.vpn_add))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text(stringResource(R.string.vpn_link)) },
                    placeholder = {
                        Text(
                            stringResource(R.string.vpn_links_hint),
                            fontSize = 10.sp,
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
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
                    ) { addLinks(link) }
                    GhostButton(
                        stringResource(R.string.vpn_qr),
                        modifier = Modifier.weight(1f),
                    ) {
                        scanLauncher.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt(resources.getString(R.string.vpn_qr_prompt))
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
                Spacer(Modifier.height(4.dp))
                GhostButton(
                    stringResource(R.string.vpn_import_text),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    textImportBody = ""
                    textImport = true
                }
            }
        }

        item {
            Text(
                stringResource(R.string.vpn_security_note),
                fontSize = 10.sp,
                color = ZmColors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Text(
                stringResource(R.string.vpn_ping_note),
                fontSize = 10.sp,
                color = ZmColors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }

    diagnostics?.let { report ->
        AlertDialog(
            onDismissRequest = { diagnostics = null },
            title = { Text(stringResource(R.string.vpn_diagnose)) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        report,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(
                        onClick = {
                            context.copyToClipboard("VPN diagnostics", report)
                        },
                    ) { Text(stringResource(R.string.vpn_copy)) }
                    TextButton(onClick = { diagnostics = null }) {
                        Text(stringResource(R.string.vpn_cancel))
                    }
                }
            },
        )
    }

    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { importError = null },
            title = { Text(stringResource(R.string.vpn_import_error)) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(message, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                TextButton(onClick = { importError = null }) {
                    Text(stringResource(R.string.vpn_cancel))
                }
            },
        )
    }

    if (textImport) {
        AlertDialog(
            onDismissRequest = { textImport = false },
            title = { Text(stringResource(R.string.vpn_import_text)) },
            text = {
                OutlinedTextField(
                    value = textImportBody,
                    onValueChange = { textImportBody = it },
                    label = { Text(stringResource(R.string.vpn_import_text_hint)) },
                    minLines = 5,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = RemoteVpnProfile.parseSubscription(textImportBody)
                        if (parsed.isEmpty()) {
                            importError = "В тексте не найдено профилей.\nСеть: ${networkType(context)}"
                        } else {
                            val added = vm.addRemoteProfiles(parsed)
                            context.toast(resources.getString(R.string.vpn_subscription_added, added))
                            textImport = false
                        }
                    },
                    enabled = textImportBody.isNotBlank(),
                ) { Text(stringResource(R.string.vpn_import_action)) }
            },
            dismissButton = {
                TextButton(onClick = { textImport = false }) {
                    Text(stringResource(R.string.vpn_cancel))
                }
            },
        )
    }

    if (renameSubscription) {
        AlertDialog(
            onDismissRequest = { renameSubscription = false },
            title = { Text(stringResource(R.string.vpn_rename_subscription)) },
            text = {
                OutlinedTextField(
                    value = renameSubscriptionText,
                    onValueChange = { renameSubscriptionText = it.take(80) },
                    label = { Text(stringResource(R.string.vpn_rename_subscription_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.renameRemoteSubscription(renameSubscriptionText)
                        renameSubscription = false
                    },
                    enabled = renameSubscriptionText.isNotBlank(),
                ) { Text(stringResource(R.string.vpn_save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameSubscription = false }) {
                    Text(stringResource(R.string.vpn_cancel))
                }
            },
        )
    }

    if (deleteSubscription) {
        AlertDialog(
            onDismissRequest = { deleteSubscription = false },
            title = { Text(stringResource(R.string.vpn_delete_subscription)) },
            text = { Text(stringResource(R.string.vpn_delete_subscription_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteRemoteSubscription()
                        deleteSubscription = false
                    },
                ) { Text(stringResource(R.string.vpn_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSubscription = false }) {
                    Text(stringResource(R.string.vpn_cancel))
                }
            },
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.vpn_rename)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it.take(60) },
                    label = { Text(stringResource(R.string.vpn_rename_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.renameRemoteProfile(target.id, renameText)
                        renameTarget = null
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text(stringResource(R.string.vpn_save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.vpn_cancel))
                }
            },
        )
    }
}

private fun profileLabel(profile: RemoteVpnProfile): String {
    val protocol = when (profile.protocol) {
        "vless" -> "VLESS"
        "trojan" -> "Trojan"
        "shadowsocks" -> "Shadowsocks"
        "vmess" -> "VMess"
        "hysteria2" -> "Hysteria"
        else -> profile.protocol
    }
    val transport = when (val type = RemoteVpnProfile.transportType(profile)) {
        "tcp" -> "TCP"
        "ws" -> "WS"
        "grpc" -> "GRPC"
        "http" -> "HTTP"
        "httpupgrade" -> "HTTPUP"
        "quic" -> "QUIC"
        else -> type.uppercase()
    }
    val security = when {
        profile.reality -> "REALITY"
        profile.protocol == "shadowsocks" -> "AEAD"
        profile.tls -> "TLS"
        else -> ""
    }
    return listOf(protocol, transport, security).filter { it.isNotBlank() }.joinToString(" / ")
}

private fun networkType(context: android.content.Context): String {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "?"
    val network = manager.activeNetwork ?: return "нет сети"
    val caps = manager.getNetworkCapabilities(network) ?: return "?"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "другая"
    }
}

private fun formatDate(timestamp: Long): String {
    if (timestamp <= 0L) return "—"
    return java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(timestamp))
}
