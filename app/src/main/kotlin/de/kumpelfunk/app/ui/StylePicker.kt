package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.glows
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate

@Composable
fun StylePicker(selected: AppStyle, accent: Accent, dark: Boolean, onSelect: (AppStyle) -> Unit) =
    Column(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(12.dp)) {
        val colors = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(14.dp)
        for (row in listOf(
            AppStyle.TIDY to R.string.style_tidy, AppStyle.SEAM to R.string.style_seam, AppStyle.COLORFUL to R.string.style_colorful,
            AppStyle.AURORA to R.string.style_aurora, AppStyle.NEON to R.string.style_neon,
        ).chunked(3)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { for ((style, label) in row) Column(
            Modifier.weight(1f, fill = false).widthIn(max = 120.dp).clip(shape).selectable(style == selected, role = Role.RadioButton) { onSelect(style) }
                .testTag("style/$style").padding(bottom = 4.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
        ) {
            Spacer(
                Modifier.fillMaxWidth().aspectRatio(.6f).clip(shape)
                    .border(if (style == selected) 3.dp else 1.dp, if (style == selected) colors.primary else colors.outline, shape)
                    .padding(if (style == selected) 3.dp else 1.dp).clip(shape).then(if (style.glows) Modifier.glowBackdrop(style).glowMiniature(style) else Modifier.miniature(style, accent, dark)),
            )
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
            // Gleich breit wie in der ersten Reihe.
            repeat(3 - row.size) { Spacer(Modifier.weight(1f, fill = false).widthIn(max = 120.dp).fillMaxWidth()) }
        }
    }

/** Kopf, zwei Zeilen und zwei Sprechblasen, ohne echte Inhalte. */
private fun Modifier.miniature(style: AppStyle, accent: Accent, dark: Boolean) = drawWithCache {
    val scheme = colorScheme(accent, dark, style)
    val own = styleColors(style, scheme, dark)
    val unit = size.width / 100f
    val top = if (style == AppStyle.SEAM) 34f else 24f
    val layers = strata(own, Size(size.width, 18f * unit), top * unit, 1.6f * unit)
    onDrawBehind {
        fun box(x: Float, y: Float, width: Float, height: Float, color: Color, round: Float) = bar(unit, x, y, width, height, color, round)
        drawRect(scheme.surface)
        drawRect(own.header, size = Size(size.width, top * unit))
        if (style == AppStyle.SEAM) layers()
        box(9f, 9f, 42f, 6f, own.onHeader, 3f)
        if (style == AppStyle.TIDY) box(8f, 22f, 84f, 11f, scheme.surfaceContainerHigh, 6f)
        for ((index, contact) in listOf(AVATAR_COLORS[5], AVATAR_COLORS[1]).withIndex()) {
            val y = 40f + index * 23f
            if (style == AppStyle.COLORFUL) box(5f, y - 3f, 90f, 21f, contactTint(contact, dark), 7f)
            box(9f, y, 15f, 15f, contact, if (style == AppStyle.COLORFUL) 5f else 7.5f)
            box(30f, y + 2f, 34f, 4f, scheme.onSurface, 2f)
            box(30f, y + 9f, 48f, 3.5f, scheme.onSurfaceVariant.copy(alpha = .6f), 1.7f)
        }
        drawRect(scheme.surfaceDim, Offset(0f, 88f * unit))
        box(8f, 97f, 56f, 20f, incomingBubble(scheme, AVATAR_COLORS[5].takeIf { style == AppStyle.COLORFUL }), 8f)
        box(36f, 124f, 56f, 20f, own.outgoing, 8f)
        box(15f, 105f, 34f, 4f, scheme.onSurface, 2f)
        box(43f, 132f, 38f, 4f, own.onOutgoing, 2f)
    }
}

private fun DrawScope.bar(unit: Float, x: Float, y: Float, width: Float, height: Float, color: Color, round: Float) =
    drawRoundRect(color, Offset(x * unit, y * unit), Size(width * unit, height * unit), CornerRadius(round * unit))

/** Zwei Karten, die Bahnen und die Leiste, wie auf der Startseite. */
private fun Modifier.glowMiniature(style: AppStyle) = drawBehind {
    val glow = glowColors(style)
    val unit = size.width / 100f
    for (x in listOf(8f, 52f)) bar(unit, x, 18f, 40f, 20f, glow.card, 6f)
    val middle = Offset(50f * unit, 72f * unit)
    for ((index, tilt) in listOf(TILT, -TILT).withIndex()) rotate(tilt, middle) {
        drawOval(glow.orbit[index % glow.orbit.size], Offset(12f * unit, 58f * unit), Size(76f * unit, 28f * unit), style = Stroke(1.6f * unit))
    }
    drawCircle(AVATAR_COLORS[1], 17f * unit, middle)
    for ((index, place) in listOf(16f to 56f, 84f to 56f, 16f to 88f, 84f to 88f).withIndex()) drawCircle(AVATAR_COLORS[index + 3], 7f * unit, Offset(place.first * unit, place.second * unit))
    bar(unit, 8f, 106f, 84f, 28f, glow.card, 7f)
    bar(unit, 8f, 144f, 84f, 15f, glow.bar, 7.5f)
    drawCircle(glow.selected, 5.5f * unit, Offset(18f * unit, 151.5f * unit))
}
