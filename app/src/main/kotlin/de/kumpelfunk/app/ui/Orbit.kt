package de.kumpelfunk.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.title
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Alles in derselben Einheit wie das Feld. [places] sind Mittelpunkte. */
class OrbitLayout(val center: Float, val friend: Float, val places: List<Pair<Float, Float>>)

/** Neigung der beiden gekreuzten Bahnen. Die Kumpels sitzen an ihren vier Enden. */
internal const val TILT = 24f
private val ENDS = listOf(180f + TILT, TILT, -TILT, 180f - TILT)

/** Alles dreht sich starr um [degrees] um die Mitte eines quadratischen Feldes, deshalb kommt sich nie jemand in die Quere. */
fun orbitLayout(field: Float, count: Int, degrees: Float): OrbitLayout {
    val friend = field * .19f
    val radius = (field - friend) / 2
    return OrbitLayout(field * .5f, friend, ENDS.take(count).map {
        val angle = (it + degrees) * PI / 180
        field / 2 + radius * cos(angle).toFloat() to field / 2 + radius * sin(angle).toFloat()
    })
}

/** Steht still, wenn Animationen in Android aus sind oder Strom gespart wird. */
internal fun mayMove(animations: Float, saving: Boolean): Boolean = animations > 0f && !saving

private fun mayMove(context: Context): Boolean = mayMove(
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f),
    context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true,
)

private const val SECONDS_PER_TURN = 150f

/**
 * Man selbst in der Mitte, [friends] auf den Bahnen. Es drehen sich nur fertige Ebenen, nichts wird dafür neu aufgebaut oder gemalt.
 * Mit [paused] steht alles still, etwa hinter einem offenen Moment, ebenso weggerollt.
 */
@Composable
fun Orbit(me: String, friends: List<Contact>, paused: Boolean, onOpen: (String) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth(), Alignment.Center) {
    val field = min(maxWidth, 340.dp)
    val pixels = with(LocalDensity.current) { field.toPx() }
    val still = remember(pixels, friends.size) { orbitLayout(pixels, friends.size, 0f) }
    val degrees = remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(false) }
    var inView by remember { mutableStateOf(true) }
    val moving = allowed && inView && !paused
    LifecycleResumeEffect(context) {
        allowed = mayMove(context)
        // Das Stromsparen kann auch angehen, während die Seite offen ist.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(from: Context, intent: Intent) { allowed = mayMove(context) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        onPauseOrDispose {
            context.unregisterReceiver(receiver)
            allowed = false
        }
    }
    LaunchedEffect(moving) {
        var before = 0L
        if (moving) while (true) {
            withInfiniteAnimationFrameNanos { now ->
                if (before != 0L) degrees.floatValue = (degrees.floatValue + (now - before) / 1e9f * 360f / SECONDS_PER_TURN) % 360f
                before = now
            }
            // Bei dem Tempo reichen 30 Bilder je Sekunde, das schont den Akku.
            delay(24)
        }
    }
    val style = LocalStyle.current
    val glow = glowColors(style)
    Box(Modifier.size(field).onGloballyPositioned { inView = !it.boundsInWindow().isEmpty }.testTag("orbit")) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = degrees.floatValue }) {
            for ((index, tilt) in listOf(TILT, -TILT).withIndex()) rotate(tilt) {
                val color = glow.orbit[index % glow.orbit.size]
                val area = Size(size.width - still.friend, size.height * .4f)
                val corner = Offset((size.width - area.width) / 2, (size.height - area.height) / 2)
                if (style == AppStyle.NEON) for (width in listOf(12.dp, 7.dp)) drawOval(color.copy(alpha = .16f), corner, area, style = Stroke(width.toPx()))
                drawOval(color, corner, area, style = Stroke((if (style == AppStyle.NEON) 3.dp else 1.2.dp).toPx()))
                drawCircle(Color.White, 3.5.dp.toPx(), Offset(center.x + area.width * .3f, center.y - area.height * .4f))
            }
        }
        val density = LocalDensity.current
        Box(Modifier.align(Alignment.Center)) {
            with(density) { Avatar(me, still.center.toDp(), ring = glow.cardEdge) }
            Text(
                stringResource(R.string.home_you),
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).background(Color(0xD9060A1C), CircleShape).padding(horizontal = 16.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge,
            )
        }
        for ((index, friend) in friends.withIndex()) {
            val spoken = stringResource(R.string.home_open_chat, friend.title)
            Box(
                Modifier.graphicsLayer {
                    val (x, y) = orbitLayout(pixels, friends.size, degrees.floatValue).places[index]
                    translationX = x - still.friend / 2
                    translationY = y - still.friend / 2
                }.clip(CircleShape).clickable(role = Role.Button) { onOpen(friend.username) }.semantics { contentDescription = spoken }.testTag("orbit/${friend.username}"),
            ) { with(density) { Avatar(friend.username, still.friend.toDp(), ring = glow.cardEdge) } }
        }
    }
}
