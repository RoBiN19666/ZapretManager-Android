package io.github.robin19666.zapretmanager.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.Schedule
import io.github.robin19666.zapretmanager.ui.SectionTitle
import io.github.robin19666.zapretmanager.ui.SwitchRow
import io.github.robin19666.zapretmanager.ui.ZmCard
import io.github.robin19666.zapretmanager.ui.ZmViewModel
import io.github.robin19666.zapretmanager.ui.theme.ZmColors
import androidx.compose.ui.res.stringResource
import io.github.robin19666.zapretmanager.R

/** Раздел «Автозапуск»: загрузка, открытие приложения и расписание. */
@Composable
internal fun AutostartCard(settings: AppSettings, vm: ZmViewModel) {
    ZmCard {
        SectionTitle(stringResource(R.string.auto_title))
        SwitchRow(
            title = stringResource(R.string.auto_launch_dpi),
            subtitle = stringResource(R.string.auto_launch_dpi_sub),
            checked = settings.autostartDpi,
            onCheckedChange = { value -> vm.updateSettings { it.copy(autostartDpi = value) } },
        )
        SwitchRow(
            title = stringResource(R.string.auto_launch_tg),
            checked = settings.autostartTg,
            onCheckedChange = { value -> vm.updateSettings { it.copy(autostartTg = value) } },
        )
        SwitchRow(
            title = stringResource(R.string.auto_open_dpi),
            subtitle = stringResource(R.string.auto_open_dpi_sub),
            checked = settings.autostartOnLaunch,
            onCheckedChange = { value -> vm.updateSettings { it.copy(autostartOnLaunch = value) } },
        )
        SwitchRow(
            title = stringResource(R.string.auto_open_tg),
            subtitle = stringResource(R.string.auto_open_tg_sub),
            checked = settings.autostartTgOnLaunch,
            onCheckedChange = { value -> vm.updateSettings { it.copy(autostartTgOnLaunch = value) } },
        )
        SwitchRow(
            title = stringResource(R.string.auto_schedule),
            subtitle = stringResource(R.string.auto_schedule_sub),
            checked = settings.scheduleEnabled,
            onCheckedChange = { value -> vm.updateSettings { it.copy(scheduleEnabled = value) } },
        )
        if (settings.scheduleEnabled) {
            TimeRow(
                title = stringResource(R.string.auto_schedule_from),
                minutes = settings.scheduleFrom,
                onPick = { value -> vm.updateSettings { it.copy(scheduleFrom = value) } },
            )
            TimeRow(
                title = stringResource(R.string.auto_schedule_to),
                minutes = settings.scheduleTo,
                onPick = { value -> vm.updateSettings { it.copy(scheduleTo = value) } },
            )
            Text(
                if (settings.scheduleFrom == settings.scheduleTo) {
                    stringResource(R.string.auto_schedule_empty)
                } else if (settings.scheduleFrom < settings.scheduleTo) {
                    stringResource(
                        R.string.auto_schedule_window,
                        Schedule.format(settings.scheduleFrom),
                        Schedule.format(settings.scheduleTo),
                    )
                } else {
                    stringResource(
                        R.string.auto_schedule_overnight,
                        Schedule.format(settings.scheduleFrom),
                        Schedule.format(settings.scheduleTo),
                    )
                },
                fontSize = 11.sp,
                color = ZmColors.textSecondary,
            )
        }
    }
}

/** Строка с временем: по нажатию открывает системный выбор времени. */
@Composable
private fun TimeRow(
    title: String,
    minutes: Int,
    onPick: (Int) -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                android.app.TimePickerDialog(
                    context,
                    { _, hour, minute -> onPick(Schedule.of(hour, minute)) },
                    minutes / 60,
                    minutes % 60,
                    true,
                ).show()
            }
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 13.sp, color = ZmColors.textPrimary)
        Text(Schedule.format(minutes), fontSize = 13.sp, color = ZmColors.accent)
    }
}
