package io.github.robin19666.zapretmanager.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import io.github.robin19666.zapretmanager.byedpi.ByeDpiVpnService
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.byedpi.Strategies
import io.github.robin19666.zapretmanager.byedpi.Strategy
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.ListProbe
import io.github.robin19666.zapretmanager.core.SiteCheck
import io.github.robin19666.zapretmanager.core.SiteListInfo
import io.github.robin19666.zapretmanager.core.SiteLists
import io.github.robin19666.zapretmanager.core.UpdateManager
import io.github.robin19666.zapretmanager.ui.ChipFlow
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.toast
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

@Composable
fun SiteListsScreen(vm: ZmViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settings by vm.settings.collectAsState()
    val dpiState by DpiEngine.state.collectAsState()
    val scope = rememberCoroutineScope()
    var lists by remember { mutableStateOf(SiteLists.info(context)) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("") }
    var checkTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var checkResults by remember { mutableStateOf<List<SiteCheck>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    var strategyFor by remember { mutableStateOf<PerDomain.ExtraList?>(null) }

    val extraConfig = remember(settings.perDomainExtraLists) {
        PerDomain.currentExtraConfig(context, settings)
    }

    fun refresh() {
        lists = SiteLists.info(context)
    }

    fun runCheck(id: String, title: String) {
        if (dpiState.phase != EnginePhase.RUNNING) {
            context.toast(resources.getString(R.string.sl_check_off))
            return
        }
        checkTarget = id to title
        checkResults = emptyList()
        checking = true
        scope.launch {
            checkResults = runCatching {
                ListProbe.check(context, id, ByeDpiVpnService.SOCKS_PORT)
            }.getOrDefault(emptyList())
            checking = false
        }
    }

    fun open(id: String) {
        selectedId = id
        text = SiteLists.load(context, id).joinToString("\n")
        report = ""
    }

    val selected = selectedId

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
                    Text(stringResource(R.string.sl_title), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        stringResource(R.string.sl_sub),
                        fontSize = 12.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        if (selected == null) {
            item {
                ZmCard {
                    Text(
                        stringResource(R.string.sl_note),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(stringResource(R.string.sl_update), modifier = Modifier.fillMaxWidth()) {
                        UpdateManager.updateComponent(context, "sites")
                        context.toast(resources.getString(R.string.sl_update_started))
                    }
                }
            }
            item {
                ZmCard {
                    SectionTitle(stringResource(R.string.sl_extra_title))
                    Text(
                        stringResource(R.string.sl_extra_hint),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                    Spacer(Modifier.height(6.dp))
                    PerDomain.extraLists.forEach { list ->
                        val config = extraConfig[list.id]
                        val mode = config?.mode ?: PerDomain.ExtraConfig.OFF
                        val count = lists.firstOrNull { it.id == list.listId }?.count ?: 0
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(list.title, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                Text(
                                    stringResource(R.string.sl_count, count),
                                    fontSize = 10.sp,
                                    color = ZmColors.textSecondary,
                                )
                            }
                            ChipFlow {
                                FilterChip(
                                    selected = mode == PerDomain.ExtraConfig.OFF,
                                    onClick = { vm.setExtraListMode(list.id, PerDomain.ExtraConfig.OFF) },
                                    label = { Text(stringResource(R.string.sl_extra_off), fontSize = 10.sp) },
                                    colors = extraChipColors(),
                                )
                                FilterChip(
                                    selected = mode == PerDomain.ExtraConfig.GLOBAL,
                                    onClick = { vm.setExtraListMode(list.id, PerDomain.ExtraConfig.GLOBAL) },
                                    label = { Text(stringResource(R.string.sl_extra_global), fontSize = 10.sp) },
                                    colors = extraChipColors(),
                                )
                                FilterChip(
                                    selected = mode == PerDomain.ExtraConfig.CUSTOM,
                                    onClick = { strategyFor = list },
                                    label = { Text(stringResource(R.string.sl_extra_custom), fontSize = 10.sp) },
                                    colors = extraChipColors(),
                                )
                            }
                            if (mode == PerDomain.ExtraConfig.CUSTOM && !config?.args.isNullOrBlank()) {
                                Text(
                                    config.args.orEmpty(),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                    color = ZmColors.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            GhostButton(
                                text = stringResource(R.string.sl_extra_check),
                                modifier = Modifier.fillMaxWidth(),
                            ) { runCheck(list.listId, list.title) }
                        }
                    }
                    if (PerDomain.extraLists.isEmpty()) {
                        Text(stringResource(R.string.sl_check_empty), fontSize = 11.sp, color = ZmColors.textSecondary)
                    }
                }
            }
            items(lists, key = { it.id }) { info ->
                ListRow(
                    info = info,
                    onOpen = { open(info.id) },
                    onCheck = { runCheck(info.id, info.title) },
                )
            }
        } else {
            item {
                ZmCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle(
                            lists.firstOrNull { it.id == selected }?.title ?: selected,
                            modifier = Modifier.weight(1f),
                        )
                        GhostButton(stringResource(R.string.sl_back_to_list), modifier = Modifier.width(120.dp)) {
                            selectedId = null
                            refresh()
                        }
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp, max = 380.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        placeholder = { Text("example.com\nsub.example.org", fontSize = 12.sp) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ZmColors.accent,
                            unfocusedBorderColor = ZmColors.divider,
                        ),
                    )
                    if (report.isNotBlank()) {
                        Text(report, fontSize = 11.sp, color = ZmColors.accent, modifier = Modifier.padding(top = 6.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(stringResource(R.string.sl_save), modifier = Modifier.fillMaxWidth()) {
                        val result = runCatching { SiteLists.save(context, selected, text) }
                            .onSuccess { saved ->
                                report = resources.getString(R.string.sl_saved, saved.summary)
                                text = SiteLists.load(context, selected).joinToString("\n")
                                refresh()
                            }
                            .onFailure { context.toast(it.message ?: resources.getString(R.string.sl_save_failed)) }
                        result.getOrNull()
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton(stringResource(R.string.sl_reset), modifier = Modifier.weight(1f)) {
                            val ok = SiteLists.reset(context, selected)
                            text = SiteLists.load(context, selected).joinToString("\n")
                            report = if (ok) {
                                resources.getString(R.string.sl_reset_done)
                            } else {
                                resources.getString(R.string.sl_reset_missing)
                            }
                            refresh()
                        }
                        GhostButton(stringResource(R.string.sl_clear), modifier = Modifier.weight(1f)) {
                            SiteLists.clear(context, selected)
                            text = ""
                            report = resources.getString(R.string.sl_cleared)
                            refresh()
                        }
                    }
                    Text(
                        stringResource(R.string.sl_hint),
                        fontSize = 10.sp,
                        color = ZmColors.textSecondary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }

    checkTarget?.let { (_, title) ->
        ListCheckDialog(
            title = title,
            checking = checking,
            results = checkResults,
            onDismiss = {
                checkTarget = null
                checkResults = emptyList()
                checking = false
            },
        )
    }

    strategyFor?.let { list ->
        ExtraStrategyDialog(
            list = list,
            onPick = { strategy ->
                vm.setExtraListMode(
                    list.id,
                    PerDomain.ExtraConfig.CUSTOM,
                    strategy.args,
                )
                strategyFor = null
            },
            onDismiss = { strategyFor = null },
        )
    }
}

@Composable
private fun ListCheckDialog(
    title: String,
    checking: Boolean,
    results: List<SiteCheck>,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .background(ZmColors.surface, MaterialTheme.shapes.large)
                .padding(16.dp),
        ) {
            Text(stringResource(R.string.sl_check_title, title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            if (checking) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(22.dp),
                        strokeWidth = 2.dp,
                        color = ZmColors.accent,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sl_check_running), fontSize = 12.sp, color = ZmColors.textSecondary)
                }
            } else if (results.isEmpty()) {
                Text(stringResource(R.string.sl_check_empty), fontSize = 12.sp, color = ZmColors.textSecondary)
            } else {
                val passed = results.count { it.ok }
                Text(
                    stringResource(R.string.sl_check_summary, passed, results.size),
                    fontSize = 12.sp,
                    color = if (passed == results.size) ZmColors.accent else ZmColors.warn,
                )
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
                    items(results, key = { it.host }) { check ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                        ) {
                            Text(
                                if (check.ok) "✓" else "✕",
                                color = if (check.ok) ZmColors.accent else ZmColors.error,
                                fontSize = 13.sp,
                                modifier = Modifier.width(20.dp),
                            )
                            Text(
                                check.host,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${check.millis} мс · ${check.detail}",
                                fontSize = 9.sp,
                                color = if (check.ok) ZmColors.textSecondary else ZmColors.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            GhostButton(stringResource(R.string.sl_check_close), modifier = Modifier.fillMaxWidth()) {
                onDismiss()
            }
        }
    }
}

@Composable
private fun ExtraStrategyDialog(
    list: PerDomain.ExtraList,
    onPick: (Strategy) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val strategies = remember { Strategies.all(context) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .background(ZmColors.surface, MaterialTheme.shapes.large)
                .padding(16.dp),
        ) {
            Text(
                stringResource(R.string.sl_strategy_title, list.title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 430.dp)) {
                items(strategies, key = { it.id }) { strategy ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(strategy) }
                            .padding(vertical = 6.dp),
                    ) {
                        Text(strategy.title, fontSize = 13.sp)
                        Text(
                            strategy.args,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            color = ZmColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            GhostButton(stringResource(R.string.sl_check_close), modifier = Modifier.fillMaxWidth()) {
                onDismiss()
            }
        }
    }
}

@Composable
private fun ListRow(info: SiteListInfo, onOpen: () -> Unit, onCheck: () -> Unit) {
    ZmCard(modifier = Modifier.clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(info.title, fontSize = 14.sp)
                Text(
                    stringResource(R.string.sl_count, info.count) +
                        if (info.modified) stringResource(R.string.sl_modified) else "",
                    fontSize = 11.sp,
                    color = if (info.modified) ZmColors.warn else ZmColors.textSecondary,
                )
            }
            GhostButton(stringResource(R.string.sl_extra_check), modifier = Modifier.width(110.dp)) {
                onCheck()
            }
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.sl_edit), fontSize = 12.sp, color = ZmColors.accent)
        }
    }
}

@Composable
private fun extraChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = ZmColors.accent.copy(alpha = 0.18f),
    selectedLabelColor = ZmColors.accent,
)
