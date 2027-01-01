package de.kumpelfunk.app.ui

import androidx.compose.ui.unit.max
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.data.AppStyle

/** Ob Uhrzeit und Akku auf einem dunklen Kopf stehen. null: wie das übrige Aussehen. */
val LocalDarkHeader = staticCompositionLocalOf<MutableState<Boolean?>> { mutableStateOf(null) }

@Composable
fun styleColors(): StyleColors {
    val colors = MaterialTheme.colorScheme
    return styleColors(LocalStyle.current, colors, !colors.isLight())
}

/** Die Farbe eines Chats. Gruppen haben keinen Benutzernamen und richten sich nach ihrem Namen, wie ihr Bild. */
fun chatColor(username: String, title: String): Color = avatarColor(if (username.startsWith("#")) title else username)

private class Header(val area: Color, val ink: Color)

/** null: durchsichtig, weil dahinter ein eigener App-Hintergrund liegt. */
@Composable
private fun header(contact: Color?): Header? = when {
    LocalBackdrop.current -> null
    contact != null && LocalStyle.current == AppStyle.COLORFUL -> Header(contact, Color.White)
    else -> styleColors().let { Header(it.header, it.onHeader) }
}

/** Legt den Kopf des gewählten Stils hinter eine Leiste mit [headerBarColors]. [tall] auf den Hauptseiten. */
@Composable
fun StyledHeader(contact: Color? = null, tall: Boolean = false, content: @Composable () -> Unit) {
    val header = header(contact) ?: return content()
    val style = LocalStyle.current
    val state = LocalDarkHeader.current
    val dark = header.area.luminance() < .4f
    DisposableEffect(state, dark) {
        state.value = dark
        onDispose { state.value = null }
    }
    when {
        style == AppStyle.SEAM -> {
            val colors = styleColors()
            Column(
                Modifier.testTag("strata").background(header.area).drawWithCache {
                    val draw = strata(colors, Size(size.width, (if (tall) 44.dp else 18.dp).toPx()), size.height, (if (tall) 3.5.dp else 2.dp).toPx())
                    onDrawBehind(draw)
                },
            ) {
                content()
                Spacer(Modifier.height(if (tall) 26.dp else 10.dp))
            }
        }
        contact != null && style == AppStyle.COLORFUL ->
            Box(Modifier.testTag("contactHeader").clip(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)).background(header.area)) { content() }
        else -> Box(Modifier.background(header.area)) { content() }
    }
}

/** Durchsichtige Leiste, den Grund malt [StyledHeader]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun headerBarColors(contact: Color? = null): TopAppBarColors {
    val ink = header(contact)?.ink ?: MaterialTheme.colorScheme.onSurface
    return TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent,
        titleContentColor = ink, navigationIconContentColor = ink, actionIconContentColor = ink,
    )
}

/** Wie [TopAppBar], wächst aber mit großer Schrift. Die von Material ist fest 64 dp hoch und schneidet den Rest ab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GrowingTopBar(
    title: @Composable () -> Unit, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
) {
    var height by remember { mutableIntStateOf(0) }
    TopAppBar(
        { Box(Modifier.wrapContentHeight(unbounded = true).onSizeChanged { height = it.height }) { title() } },
        navigationIcon = navigationIcon, actions = actions, colors = colors,
        expandedHeight = max(TopAppBarDefaults.TopAppBarExpandedHeight, with(LocalDensity.current) { height.toDp() } + 8.dp),
    )
}

/** Unterseiten bleiben in jedem Stil schlicht. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) =
    GrowingTopBar({ Text(title) }, navigationIcon = { BackButton(onBack) }, actions = actions,
        colors = if (LocalBackdrop.current) headerBarColors() else TopAppBarDefaults.topAppBarColors())

/** Zwei Schieferschichten und die Kupferader dazwischen, am unteren Rand von [bottom]. */
internal fun strata(colors: StyleColors, band: Size, bottom: Float, vein: Float): DrawScope.() -> Unit {
    val top = bottom - band.height
    fun x(value: Float) = value / 300f * band.width
    fun y(value: Float) = top + value / 60f * band.height
    fun Path.curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = cubicTo(x(a), y(b), x(c), y(d), x(e), y(f))
    fun Path.close(to: Float) { lineTo(x(300f), to); lineTo(0f, to); close() }
    val upper = Path().apply {
        moveTo(0f, y(22f)); curve(60f, 6f, 110f, 34f, 170f, 22f); curve(230f, 10f, 260f, 8f, 300f, 20f); close(bottom)
    }
    fun seam() = Path().apply { moveTo(0f, y(40f)); curve(70f, 24f, 120f, 50f, 180f, 38f); curve(240f, 26f, 270f, 28f, 300f, 38f) }
    val lower = seam().apply { close(bottom) }
    val line = seam()
    return {
        drawPath(upper, colors.layer)
        drawPath(lower, colors.layerDeep)
        drawPath(line, colors.vein, style = Stroke(vein))
    }
}

/** Zwei Grubenlampen im Berg, verbunden durch die Ader. Reine Zierde, deshalb ohne Beschreibung. */
@Composable
fun MiningLamps(modifier: Modifier = Modifier) {
    val colors = styleColors()
    Spacer(
        modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(286f / 210f).drawWithCache {
            val unit = size.width / 286f
            fun Path.curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) =
                cubicTo(a * unit, b * unit, c * unit, d * unit, e * unit, f * unit)
            fun layer(vararg p: Float) = Path().apply {
                moveTo(0f, p[0] * unit); curve(p[1], p[2], p[3], p[4], p[5], p[6]); curve(p[7], p[8], p[9], p[10], 286f, p[11])
                lineTo(size.width, size.height); lineTo(0f, size.height); close()
            }
            val upper = layer(70f, 60f, 50f, 110f, 90f, 170f, 72f, 230f, 54f, 250f, 54f, 68f)
            val lower = layer(148f, 60f, 130f, 120f, 170f, 180f, 148f, 240f, 126f, 250f, 130f, 144f)
            val vein = Path().apply {
                moveTo(72f * unit, 102f * unit); lineTo(72f * unit, 140f * unit)
                curve(120f, 140f, 130f, 162f, 180f, 148f); curve(214f, 138f, 214f, 130f, 214f, 102f)
            }
            onDrawBehind {
                drawRect(colors.header)
                drawPath(upper, colors.layer)
                drawPath(lower, colors.layerDeep)
                drawPath(vein, colors.vein, style = Stroke(5f * unit, cap = StrokeCap.Round))
                lamp(72f * unit, 72f * unit, unit, colors.vein)
                lamp(214f * unit, 72f * unit, unit, colors.vein)
            }
        },
    )
}

private fun DrawScope.lamp(x: Float, y: Float, unit: Float, glow: Color) {
    val metal = Color(0xFFC9D3D9)
    fun box(left: Float, top: Float, width: Float, height: Float, color: Color, round: Float = 0f) = drawRoundRect(
        color, Offset(x + left * unit, y + top * unit), Size(width * unit, height * unit), CornerRadius(round * unit),
    )
    drawCircle(glow.copy(alpha = .22f), 36f * unit, Offset(x, y + 6f * unit))
    drawArc(metal, 180f, 180f, false, Offset(x - 9f * unit, y - 29f * unit), Size(18f * unit, 18f * unit), style = Stroke(3f * unit))
    box(-12f, -20f, 24f, 8f, metal, 3f)
    box(-9f, -12f, 18f, 30f, Color(0xFFFFD9A8))
    val flame = Path().apply {
        moveTo(x, y - 6f * unit)
        cubicTo(x + 5f * unit, y + 1f * unit, x + 6f * unit, y + 4f * unit, x + 6f * unit, y + 7f * unit)
        cubicTo(x + 6f * unit, y + 15f * unit, x - 6f * unit, y + 15f * unit, x - 6f * unit, y + 7f * unit)
        cubicTo(x - 6f * unit, y + 4f * unit, x - 5f * unit, y + 1f * unit, x, y - 6f * unit)
    }
    drawPath(flame, Color(0xFFC9661F))
    box(-13f, 18f, 26f, 12f, metal, 3f)
}
