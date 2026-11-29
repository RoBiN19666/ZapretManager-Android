package io.github.robin19666.zapretmanager.ui.screens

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.robin19666.zapretmanager.core.SiteListInfo
import io.github.robin19666.zapretmanager.core.SiteLists
import io.github.robin19666.zapretmanager.core.UpdateManager
import io.github.robin19666.zapretmanager.ui.GhostButton
import io.github.robin19666.zapretmanager.ui.PrimaryButton
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.toast
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import io.github.robin19666.zapretmanager.ui.LocalNavBarInset
import io.github.robin19666.zapretmanager.ui.LocalTopBarInset
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

@Composable
fun SiteListsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var lists by remember { mutableStateOf(SiteLists.info(context)) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("") }

    fun refresh() {
        lists = SiteLists.info(context)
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
                        context.toast(context.getString(R.string.sl_update_started))
                    }
                }
            }
            items(lists, key = { it.id }) { info ->
                ListRow(info) { open(info.id) }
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
                                report = context.getString(R.string.sl_saved, saved.summary)
                                text = SiteLists.load(context, selected).joinToString("\n")
                                refresh()
                            }
                            .onFailure { context.toast(it.message ?: context.getString(R.string.sl_save_failed)) }
                        result.getOrNull()
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton(stringResource(R.string.sl_reset), modifier = Modifier.weight(1f)) {
                            val ok = SiteLists.reset(context, selected)
                            text = SiteLists.load(context, selected).joinToString("\n")
                            report = if (ok) {
                                context.getString(R.string.sl_reset_done)
                            } else {
                                context.getString(R.string.sl_reset_missing)
                            }
                            refresh()
                        }
                        GhostButton(stringResource(R.string.sl_clear), modifier = Modifier.weight(1f)) {
                            SiteLists.clear(context, selected)
                            text = ""
                            report = context.getString(R.string.sl_cleared)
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
}

@Composable
private fun ListRow(info: SiteListInfo, onOpen: () -> Unit) {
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
            Text(stringResource(R.string.sl_edit), fontSize = 12.sp, color = ZmColors.accent)
        }
    }
}
