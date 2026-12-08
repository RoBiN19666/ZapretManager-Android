package io.github.robin19666.zapretmanager.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.robin19666.zapretmanager.ui.theme.ZmColors

/**
 * Строка результата прогона — теста стратегий или автоподбора.
 *
 * Строка целиком кликабельна и нажатие применяет именно этот вариант, поэтому
 * найденную стратегию не нужно искать в общем списке. Подсветка с галочкой
 * показывает, что вариант уже работает.
 */
@Composable
internal fun RunResultRow(
    title: String,
    args: String,
    summary: String,
    note: String,
    active: Boolean,
    /** Результат хоть что-то прошёл: счётчик красим акцентом, а не серым. */
    summaryPassed: Boolean = true,
    /**
     * Во время прогона строки неактивны: применение перезапустило бы движок
     * посреди проверки и испортило результат текущей стратегии.
     */
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .background(
                if (active) ZmColors.accent.copy(alpha = 0.08f) else ZmColors.surface,
                RoundedCornerShape(14.dp),
            )
            .border(
                1.dp,
                if (active) ZmColors.accent else ZmColors.divider,
                RoundedCornerShape(14.dp),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (active) ZmColors.accent else ZmColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (args.isNotBlank()) {
                    Text(
                        args,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = ZmColors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                summary,
                fontSize = 12.sp,
                color = if (active || summaryPassed) ZmColors.accent else ZmColors.textSecondary,
                maxLines = 1,
            )
            if (active) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = ZmColors.accent,
                )
            }
        }
        if (note.isNotBlank()) {
            Text(
                note,
                fontSize = 10.sp,
                color = ZmColors.textSecondary,
                // Проверок три, и при нескольких сбоях нужно видеть все причины,
                // а не только первую.
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * Подпись «когда сохранено» в коротком формате. Локаль — `Locale.getDefault()`,
 * чтобы дата шла за языком интерфейса, а не за системными ресурсами.
 */
internal fun savedAtText(savedAt: Long): String =
    if (savedAt <= 0L) {
        ""
    } else {
        java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.SHORT,
            java.text.DateFormat.SHORT,
        ).format(java.util.Date(savedAt))
    }
