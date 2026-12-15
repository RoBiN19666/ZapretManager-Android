package io.github.robin19666.zapretmanager.ui.screens

import android.content.Intent
import android.net.VpnService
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.robin19666.zapretmanager.byedpi.AUTO_RESULT_ORDER
import io.github.robin19666.zapretmanager.byedpi.Autotuner
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.NetworkSnapshot
import io.github.robin19666.zapretmanager.core.TuningGuard
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.RunResultRow
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmProgressBar
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.copyToClipboard
import io.github.robin19666.zapretmanager.ui.savedAtText
import io.github.robin19666.zapretmanager.ui.toast
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

/**
 * Р“Р»СѓР±РѕРєРёР№ Р°РІС‚РѕРїРѕРґР±РѕСЂ: РїРµСЂРµР±РѕСЂ РїР°СЂР°РјРµС‚СЂРѕРІ byedpi РЅР° Р¶РёРІРѕРј С‚СѓРЅРЅРµР»Рµ.
 * РС‚РѕРі вЂ” РіРѕС‚РѕРІР°СЏ СЃС‚СЂРѕРєР° Р°СЂРіСѓРјРµРЅС‚РѕРІ, РєРѕС‚РѕСЂСѓСЋ РјРѕР¶РЅРѕ РїСЂРёРјРµРЅРёС‚СЊ Рё СЃРѕС…СЂР°РЅРёС‚СЊ.
 */
@Composable
fun AutotuneScreen(vm: ZmViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by Autotuner.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val tuningActive by TuningGuard.active.collectAsState()
    val orderedResults = remember(state.results) {
        state.results.sortedWith(AUTO_RESULT_ORDER)
    }
    val savedLabel = remember(state.savedAt) { savedAtText(state.savedAt) }
    val currentNetwork = remember(state.networkKey) {
        val snapshot = NetworkInfo.current(context)
        if (snapshot.kind == NetworkSnapshot.KIND_NONE) "" else snapshot.label
    }

    val startOrCancel: () -> Unit = {
        if (state.running) {
            Autotuner.cancel()
        } else if (tuningActive) {
            context.toast(resources.getString(R.string.at_busy))
        } else {
            val consent = VpnService.prepare(context)
            if (consent != null) {
                runCatching {
                    context.startActivity(consent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                context.toast(resources.getString(R.string.at_vpn))
            } else {
                Autotuner.start(context)
            }
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp + LocalTopBarInset.current, bottom = 16.dp + LocalNavBarInset.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.set_back), tint = ZmColors.textSecondary)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.at_title), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        stringResource(R.string.at_sub),
                        fontSize = 12.sp,
                        color = ZmColors.textSecondary,
                    )
                }
            }
        }

        item {
            ZmCard {
                Text(
                    stringResource(R.string.at_scope_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.at_scope_full),
                    fontSize = 12.sp,
                    color = ZmColors.textSecondary,
                )
            }
        }

        item {
            ZmCard {
                if (state.running) {
                    Text(
                        state.stage.ifBlank { stringResource(R.string.at_preparing) },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.at_progress, state.index, state.total),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    ZmProgressBar(
                        progress = state.progress,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    state.current?.let { candidate ->
                        Spacer(Modifier.height(8.dp))
                        Text(candidate.label, fontSize = 12.sp)
                        Text(
                            candidate.args,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = ZmColors.textSecondary,
                        )
                    }
                } else {
                    Text(
                        state.message.ifBlank { stringResource(R.string.at_ready) },
                        fontSize = 12.sp,
                        color = ZmColors.textSecondary,
                    )
                }
                Text(
                    if (currentNetwork.isBlank()) {
                        stringResource(R.string.strat_no_network)
                    } else {
                        stringResource(R.string.strat_network_now, currentNetwork)
                    },
                    fontSize = 11.sp,
                    color = ZmColors.textSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        text = if (state.running) stringResource(R.string.at_stop) else stringResource(R.string.at_start),
                        modifier = Modifier.weight(1f),
                        enabled = state.running || !tuningActive,
                    ) { startOrCancel() }
                    GhostButton(
                        text = stringResource(R.string.at_apply_best),
                        modifier = Modifier.width(160.dp),
                        enabled = !state.running && !tuningActive && state.best != null,
                    ) {
                        state.best?.let { best ->
                            val profile = Autotuner.apply(context, best)
                            Autotuner.saveBest(context, best)
                            vm.refreshStrategies()
                            context.toast(
                                if (profile != null) {
                                    resources.getString(R.string.at_applied_profile, profile)
                                } else {
                                    resources.getString(R.string.at_applied, best.summary)
                                },
                            )
                        }
                    }
                }
            }
        }

        val best = state.best
        if (best != null) {
            item {
                ZmCard {
                    SectionTitle(stringResource(R.string.at_best))
                    Text(
                        best.candidate.args,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = ZmColors.accent,
                    )
                    Text(best.summary, fontSize = 11.sp, color = ZmColors.textSecondary)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton(stringResource(R.string.at_copy), modifier = Modifier.weight(1f)) {
                            context.copyToClipboard(resources.getString(R.string.at_clip), best.candidate.args)
                        }
                        GhostButton(stringResource(R.string.at_save_file), modifier = Modifier.weight(1f)) {
                            Autotuner.saveBest(context, best)
                            context.toast(resources.getString(R.string.at_saved_file))
                        }
                    }
                }
            }
        }

        if (orderedResults.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(
                        stringResource(R.string.at_results, orderedResults.size),
                        Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            Autotuner.clear(context)
                            context.toast(resources.getString(R.string.at_results_cleared))
                        },
                        enabled = !state.running,
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.run_clear),
                            tint = ZmColors.textSecondary,
                        )
                    }
                }
            }
            item {
                Column {
                    if (savedLabel.isNotBlank()) {
                        Text(
                            if (state.networkLabel.isBlank()) {
                                stringResource(R.string.run_saved_at, savedLabel)
                            } else {
                                stringResource(
                                    R.string.run_saved_at_network,
                                    savedLabel,
                                    state.networkLabel,
                                )
                            },
                            fontSize = 11.sp,
                            color = ZmColors.textSecondary,
                        )
                    }
                    if (state.interrupted) {
                        Text(
                            stringResource(R.string.at_results_interrupted),
                            fontSize = 11.sp,
                            color = ZmColors.warn,
                        )
                    }
                    Text(
                        stringResource(R.string.at_results_hint),
                        fontSize = 11.sp,
                        color = ZmColors.textSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            itemsIndexed(
                orderedResults,
                key = { index, _ -> "auto-result-$index" },
            ) { _, result ->
                RunResultRow(
                    title = result.candidate.label,
                    args = result.candidate.args,
                    summary = result.summary,
                    // note уже пустой у полностью успешного кандидата; при total=0
                    // (движок не стартовал) раньше он скрывался из-за 0 < 0.
                    note = result.note,
                    active = settings.customArgs.trim() == result.candidate.args.trim() &&
                        result.candidate.args.isNotBlank(),
                    summaryPassed = result.passed > 0,
                    enabled = !state.running && !tuningActive,
                    onClick = {
                        val profile = Autotuner.apply(context, result)
                        context.toast(
                            if (profile != null) {
                                resources.getString(R.string.at_applied_profile, profile)
                            } else {
                                resources.getString(R.string.run_applied, result.candidate.label)
                            },
                        )
                    },
                )
            }
        }
    }
}