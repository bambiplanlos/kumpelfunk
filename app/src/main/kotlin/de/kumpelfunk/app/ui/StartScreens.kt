package de.kumpelfunk.app.ui

import androidx.compose.material3.TextButton
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Statt einer leeren Chatliste. Sieht auch dann so aus, wenn es nur versteckte Chats gibt. */
@Composable
fun StartPicture(onShowCode: () -> Unit, onScan: () -> Unit, onInvite: () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
) {
    val colors = MaterialTheme.colorScheme
    when (LocalStyle.current) {
        // Schmaler als der Bildschirm, damit auch „Jemanden einladen“ noch ins Bild passt.
        // Die Grenze zuerst, sonst wächst das Bild im Querformat mit.
        AppStyle.SEAM -> MiningLamps(Modifier.widthIn(max = 320.dp).fillMaxWidth(.7f).clip(RoundedCornerShape(24.dp)))
        AppStyle.TIDY, AppStyle.AURORA, AppStyle.NEON -> Box(Modifier.padding(top = 32.dp).size(120.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
            Icon(painterResource(R.drawable.ic_hammers), null, Modifier.size(72.dp), tint = colors.onPrimaryContainer)
        }
        AppStyle.COLORFUL -> TwoBubbles(Modifier.padding(top = 32.dp).size(200.dp, 130.dp))
    }
    Text(
        stringResource(R.string.start_title), Modifier.padding(top = 16.dp), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleLarge,
    )
    Text(
        stringResource(R.string.start_text), Modifier.padding(horizontal = 16.dp), color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
    )
    Button(onShowCode, Modifier.padding(top = 8.dp).fillMaxWidth()) {
        Icon(painterResource(R.drawable.ic_qr), null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.start_show_code))
    }
    OutlinedButton(onScan, Modifier.fillMaxWidth()) { Text(stringResource(R.string.scan_code)) }
    TextButton(onInvite) { Text(stringResource(R.string.invite_title)) }
}

@Composable
private fun TwoBubbles(modifier: Modifier) = Canvas(modifier) {
    val unit = size.width / 200f
    fun bubble(x: Float, y: Float, tip: Path, color: Color) {
        drawRoundRect(color, Offset(x * unit, y * unit), Size(114f * unit, 68f * unit), CornerRadius(18f * unit))
        drawPath(tip, color)
    }
    fun tip(vararg p: Float) = Path().apply {
        moveTo(p[0] * unit, p[1] * unit); lineTo(p[2] * unit, p[3] * unit); lineTo(p[4] * unit, p[5] * unit); close()
    }
    bubble(6f, 6f, tip(24f, 70f, 24f, 98f, 48f, 72f), AVATAR_COLORS[5])
    bubble(80f, 40f, tip(150f, 106f, 176f, 126f, 176f, 104f), AVATAR_COLORS[6])
    for (x in listOf(117f, 137f, 157f)) drawCircle(Color.White, 6f * unit, Offset(x * unit, 74f * unit))
}

@Composable
fun OwnCodeScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Scaffold(topBar = { PageBar(stringResource(R.string.own_code), onBack) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.own_code_explain), textAlign = TextAlign.Center)
            OwnCode(container)
            OutlinedButton({
                scope.launch { withContext(Dispatchers.IO) { ownCodeText(container) }?.let { shareCode(context, it) } }
            }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.own_code_share)) }
            Text(
                stringResource(R.string.own_code_share_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
