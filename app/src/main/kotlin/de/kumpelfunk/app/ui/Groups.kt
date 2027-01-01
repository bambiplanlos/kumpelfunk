package de.kumpelfunk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import de.kumpelfunk.app.data.glows
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Zusammengehörige Zeilen auf einer Fläche, mit Überschrift darüber. */
@Composable
fun Group(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column {
    if (title != null) {
        Text(
            title, Modifier.padding(start = 8.dp, bottom = 6.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
        )
    }
    val style = LocalStyle.current
    val shape = RoundedCornerShape(16.dp)
    Surface(
        if (style.glows) Modifier.fillMaxWidth().glowCard(style, 16.dp) else Modifier.fillMaxWidth(), shape,
        if (style.glows) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface,
    ) {
        Column(content = content)
    }
}

@Composable
fun GroupDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

@Composable
fun ActionRow(
    icon: Painter, title: String, subtitle: String? = null, enabled: Boolean = true, danger: Boolean = false,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) colors.error else colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) colors.error else if (enabled) colors.onSurface else colors.outline)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
