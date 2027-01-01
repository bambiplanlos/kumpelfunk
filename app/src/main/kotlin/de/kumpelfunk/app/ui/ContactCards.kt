package de.kumpelfunk.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ContactStats
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.ownTitle
import de.kumpelfunk.core.store.reachable
import de.kumpelfunk.core.store.title
import kotlin.math.abs

private val BARS = listOf(Color(0xFF21C7F3), Color(0xFF8A6BFF), Color(0xFFFF4F9E))

/** Großes Bild, Name und Knöpfe oben auf der Kontaktseite der leuchtenden Stile. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactHero(container: AppContainer, contact: Contact, loaded: Boolean, onChat: () -> Unit) = Column(
    Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
) {
    val colors = MaterialTheme.colorScheme
    val style = LocalStyle.current
    val statuses by container.client.statuses.collectAsStateWithLifecycle()
    val status = statusFor(contact, statuses)
    Box(Modifier.padding(vertical = 14.dp)) {
        Avatar(contact.username, 150.dp, ring = glowColors(style).cardEdge.takeIf { style != AppStyle.NEON })
        if (style == AppStyle.NEON) Canvas(Modifier.matchParentSize()) {
            for ((index, tilt) in listOf(-14f, 18f).withIndex()) rotate(tilt) {
                val area = Size(size.width * 1.22f, size.height * 1.06f)
                val corner = Offset((size.width - area.width) / 2, (size.height - area.height) / 2)
                val color = glowColors(style).orbit[index]
                for (width in listOf(12.dp, 7.dp)) drawOval(color.copy(alpha = .16f), corner, area, style = Stroke(width.toPx()))
                drawOval(color, corner, area, style = Stroke(2.5.dp.toPx()))
            }
        }
        statusText(status)?.let {
            Text(
                it, Modifier.align(Alignment.BottomCenter).background(if (status?.kind == StatusKind.ONLINE) Color(0xFF0B6B40) else colors.surfaceContainerHigh, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
    Text(contact.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    if (contact.nickname != null) Text(contact.ownTitle, color = colors.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (contact.verified) Icon(Icons.Default.Lock, null, Modifier.size(16.dp), tint = colors.primary)
        Text(if (!loaded) "" else stringResource(if (contact.verified) R.string.contact_key_done else R.string.contact_key_open), color = colors.onSurfaceVariant)
    }
    InterestWords(contact)
    var error by remember { mutableStateOf<Int?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        HeroChip(R.string.contact_chat, painterResource(R.drawable.ic_chat), onChat)
        if (contact.reachable) CallActions(container, contact.username, { error = it }) { onVoice, onVideo ->
            HeroChip(R.string.contact_call, rememberVectorPainter(Icons.Default.Call), onVoice)
            HeroChip(R.string.contact_video, painterResource(R.drawable.ic_videocam), onVideo)
        }
    }
    error?.let { Text(stringResource(it), color = colors.error, textAlign = TextAlign.Center) }
}

@Composable
private fun HeroChip(label: Int, icon: Painter, onClick: () -> Unit) =
    AssistChip(onClick, { Text(stringResource(label)) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) }, shape = CircleShape)

/** „Ihr zwei“ und „Verlauf“. Gezählt wird im Hintergrund und nur auf diesem Handy. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactStatsCards(container: AppContainer, username: String) {
    val stats by remember(username) { container.store.observeContactStats(username) }.collectWhileVisible()
    // Die Karten stehen sofort in voller Höhe da. Kämen sie erst nach dem Zählen, rutschten die Zeilen darunter unter dem Finger weg.
    val now = stats
    GlowCard(Modifier.testTag("stats")) {
        Text(stringResource(R.string.stats_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        val bars = @Composable { modifier: Modifier -> Bars(now, modifier) }
        // Bei großer Schrift steht der Kreis über den Balken.
        if (LocalStyle.current != AppStyle.NEON) bars(Modifier.fillMaxWidth())
        else if (LocalDensity.current.fontScale >= 1.3f) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Ring(now)
            bars(Modifier.fillMaxWidth())
        } else Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Ring(now)
            bars(Modifier.weight(1f))
        }
        Text(stringResource(R.string.stats_note), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    GlowCard(Modifier.testTag("days")) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(stringResource(R.string.stats_days), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            now?.change?.let {
                Text(
                    stringResource(if (it > 0) R.string.stats_more else if (it < 0) R.string.stats_less else R.string.stats_same, abs(it)),
                    color = if (it > 0) Color(0xFF6FE39B) else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        val any = now == null || now.days.any { it > 0 }
        Text(
            stringResource(if (any) R.string.stats_days_hint else R.string.stats_days_none), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Days(now?.days.orEmpty(), if (LocalStyle.current == AppStyle.NEON) Color(0xFFC45CFF) else BARS[0])
    }
}

@Composable
private fun Bars(stats: ContactStats?, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(8.dp)) {
    val values = listOf(R.string.stats_messages to stats?.messages, R.string.stats_media to stats?.media, R.string.stats_calls to stats?.calls)
    val most = values.maxOf { it.second ?: 0 }.coerceAtLeast(1)
    for ((index, value) in values.withIndex()) Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row {
            Text(stringResource(value.first), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${value.second ?: "–"}", style = MaterialTheme.typography.bodyMedium)
        }
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp).drawBehind {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(Color.White.copy(alpha = .18f), cornerRadius = round)
            val amount = value.second ?: 0
            if (amount > 0) drawRoundRect(BARS[index], size = Size((size.width * amount / most).coerceAtLeast(size.height), size.height), cornerRadius = round)
        })
    }
}

@Composable
private fun Ring(stats: ContactStats?) = Box(Modifier.size(104.dp), Alignment.Center) {
    Canvas(Modifier.matchParentSize().padding(6.dp)) {
        drawCircle(Color.White.copy(alpha = .14f), style = Stroke(7.dp.toPx()))
        var start = -90f
        for ((index, value) in listOfNotNull(stats?.messages, stats?.media, stats?.calls).withIndex()) {
            val sweep = 360f * value / (stats?.total ?: 0).coerceAtLeast(1)
            if (value > 0) for ((width, alpha) in listOf(13.dp to .2f, 7.dp to 1f)) drawArc(BARS[index].copy(alpha = alpha), start, sweep, false, style = Stroke(width.toPx()))
            start += sweep
        }
    }
    val tiny = with(LocalDensity.current) { 20.dp.toSp() to 11.dp.toSp() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${stats?.total ?: "–"}", fontSize = tiny.first, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.stats_total), fontSize = tiny.second, lineHeight = tiny.second)
    }
}

@Composable
private fun Days(days: List<Int>, color: Color) {
    val spoken = if (days.isEmpty()) "" else stringResource(R.string.stats_days_spoken, days.sum(), days.last())
    Canvas(Modifier.padding(top = 10.dp).fillMaxWidth().height(56.dp).semantics { contentDescription = spoken }) { days(days, color) }
}

private fun DrawScope.days(days: List<Int>, color: Color) {
    if (days.isEmpty()) return
    val most = days.max().coerceAtLeast(1)
    val line = Path()
    for ((index, value) in days.withIndex()) {
        val x = size.width * index / (days.size - 1)
        val y = size.height * (1 - .92f * value / most) - 2.dp.toPx() * value / most
        if (index == 0) line.moveTo(x, y) else line.lineTo(x, y)
    }
    val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
    drawPath(area, color.copy(alpha = .25f))
    drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
