package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.data.glows

/** Die Schrift der Nachrichten in der gewählten Größe. */
@Composable
fun messageStyle(size: TextSize): TextStyle = LocalTextStyle.current.let {
    it.copy(fontSize = it.fontSize * size.scale, lineHeight = it.lineHeight * size.scale)
}

@Composable
fun AppearanceSettings(container: AppContainer, onWallpaper: () -> Unit, onAppWallpaper: () -> Unit) = Group {
    val settings = container.settings
    val mode by settings.themeMode.collectAsStateWithLifecycle()
    val accent by settings.accent.collectAsStateWithLifecycle()
    val wallpapers by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val wallpaper = container.wallpapers.of(null, wallpapers)
    val size by settings.textSize.collectAsStateWithLifecycle()
    val style by settings.style.collectAsStateWithLifecycle()
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.style))
        StylePicker(style, accent, !MaterialTheme.colorScheme.isLight(), settings::setStyle)
        if (style.glows) Note(stringResource(R.string.style_glow_hint))
        else Choices(null, mode, settings::setThemeMode, listOf(
            ThemeMode.AUTO to R.string.theme_auto, ThemeMode.LIGHT to R.string.theme_light, ThemeMode.DARK to R.string.theme_dark,
        ))
        if (!style.glows) {
            Text(stringResource(R.string.accent))
            AccentRow(accent, settings::setAccent)
        }
        Choices(R.string.text_size, size, settings::setTextSize, listOf(
            TextSize.SMALL to R.string.size_small, TextSize.NORMAL to R.string.size_normal,
            TextSize.LARGE to R.string.size_large, TextSize.HUGE to R.string.size_huge,
        ))
        val colors = MaterialTheme.colorScheme
        val frame = RoundedCornerShape(12.dp)
        Box(Modifier.fillMaxWidth().clip(frame).border(1.dp, colors.outlineVariant, frame)) {
            ChatBackdrop(wallpaper, wallpaperPhoto(container, wallpaper), Modifier.matchParentSize())
            Text(
                stringResource(R.string.appearance_preview),
                Modifier.padding(12.dp).align(Alignment.CenterEnd).clip(RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp))
                    .background(styleColors().outgoing).padding(horizontal = 12.dp, vertical = 8.dp),
                color = styleColors().onOutgoing, style = messageStyle(size),
            )
        }
    }
    GroupDivider()
    ActionRow(
        painterResource(R.drawable.ic_image), stringResource(R.string.chat_background),
        stringResource(wallpaperName(wallpaper.background)), onClick = onWallpaper,
    )
    GroupDivider()
    ActionRow(
        painterResource(R.drawable.ic_image), stringResource(R.string.app_background),
        if (style.glows) stringResource(R.string.app_background_rests) else wallpapers[Wallpapers.APP]?.let { stringResource(wallpaperName(it.background)) } ?: stringResource(R.string.app_background_hint),
        onClick = onAppWallpaper,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(title: Int?, selected: T, onSelect: (T) -> Unit, options: List<Pair<T, Int>>) = Column {
    if (title != null) Text(stringResource(title))
    FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            FilterChip(value == selected, { onSelect(value) }, { Text(stringResource(label)) },
                Modifier.semantics { role = Role.RadioButton })
        }
    }
}

@Composable
private fun AccentRow(selected: Accent, onSelect: (Accent) -> Unit) = Row(Modifier.selectableGroup()) {
    for ((accent, label) in listOf(
        Accent.COPPER to R.string.accent_copper, Accent.BLUE to R.string.accent_blue, Accent.GREEN to R.string.accent_green,
        Accent.PURPLE to R.string.accent_purple, Accent.SLATE to R.string.accent_slate,
    )) {
        val name = stringResource(label)
        val ring = if (accent == selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHigh
        Box(
            Modifier.size(48.dp).clip(CircleShape).selectable(accent == selected, role = Role.RadioButton) { onSelect(accent) }
                .semantics { contentDescription = name }.padding(4.dp).border(2.5.dp, ring, CircleShape)
                .padding(5.dp).background(swatch(accent), CircleShape),
        )
    }
}
