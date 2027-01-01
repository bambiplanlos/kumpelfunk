package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.icu.text.IDNA
import android.net.Uri
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R

/** Leer- und unsichtbare Zeichen beenden einen Link, auch solche, die die Schreibrichtung drehen. */
private val LINK = Regex("(?i)(?<![\\p{L}\\p{N}@._/-])(?:https?://|www\\.)[^\\s\\p{C}\\p{Z}<>\"„“”«»‚‘‹›\\\\]+")
private const val AT_END = ".,;:!?'’*_~…"
private val HOST = Regex("[a-z0-9_](?:[a-z0-9_-]*[a-z0-9_])?(?:\\.[a-z0-9_](?:[a-z0-9_-]*[a-z0-9_])?)+\\.?")
private const val LONGEST_HOST = 254

/** Endet ein Name auf eine Zahl, lesen Browser ihn als Adresse, auch in ungewohnter Schreibweise. Nur die gewohnte sagt, wohin es geht. */
private val NUMBER = Regex("[0-9]+|0x[0-9a-f]*")
private val ADDRESS = Regex("(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(?:\\.(?!$)|$)){4}")

/** Compose stürzt ab 32 eigenen Aktionen ab, sobald eine Bedienungshilfe läuft. */
private const val MOST_ACTIONS = 20

/** Wo in [text] Webadressen stehen. Andere Arten von Links gibt es hier nicht. */
fun webLinks(text: String): List<IntRange> = LINK.findAll(text).mapNotNull { match ->
    // Fremder Text kann aus Tausenden Klammern bestehen, darum wird nur einmal gezählt.
    val spare = listOf("()", "[]", "{}").associate { pair -> pair[1] to match.value.count { it == pair[1] } - match.value.count { it == pair[0] } }.toMutableMap()
    var end = match.value.length
    while (end > 0) {
        val last = match.value[end - 1]
        val closing = spare[last] ?: 0
        if (last !in AT_END && closing <= 0) break
        if (last in spare) spare[last] = closing - 1
        end--
    }
    val link = match.value.take(end)
    (match.range.first until match.range.first + link.length).takeIf { '.' in hostOf(link).trim('.') }
}.toList()

private fun parts(link: String): Triple<String, String, String> {
    val scheme = if (link.startsWith("http://", ignoreCase = true)) "http://" else "https://"
    val rest = if ("://" in link.take(8)) link.substringAfter("://") else link
    val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
    return Triple(scheme, rest.take(end), rest.drop(end))
}

private fun hostOf(link: String) = parts(link).second.substringAfterLast('@').substringBefore(':')

/** [url] ist, was sich öffnet, [host], wem die Seite gehört. */
data class LinkTarget(val url: String, val host: String)

/** Name und Passwort vor dem @ dienen nur zum Täuschen und fallen weg. [ascii] schreibt fremde Buchstaben im Namen um. null: nicht zu öffnen. */
fun linkTarget(link: String, ascii: (String) -> String? = ::asciiHost): LinkTarget? {
    val (scheme, place, rest) = parts(link)
    val address = place.substringAfterLast('@')
    val name = address.substringBefore(':')
    // Vor dem Umschreiben, denn das dauert bei überlangen Namen immer länger.
    if (name.length > LONGEST_HOST) return null
    // Gewöhnliche Namen bleiben, wie sie sind. Die Umschreibung lehnt manche ab, die jeder Browser öffnet.
    val plain = name.all { it.code < 128 } && name.split('.').none { it.startsWith("xn--", ignoreCase = true) }
    val host = (if (plain) name else ascii(name))?.lowercase()?.takeIf { it.length <= LONGEST_HOST && HOST.matches(it) } ?: return null
    if (NUMBER.matches(host.trimEnd('.').substringAfterLast('.')) && !ADDRESS.matches(host)) return null
    val port = address.substringAfter(':', "")
    if (port.any { it !in '0'..'9' }) return null
    return LinkTarget(scheme + host + (if (port.isEmpty()) "" else ":$port") + rest, host)
}

/** Nach denselben Regeln wie die Browser. */
private fun asciiHost(host: String): String? {
    val info = IDNA.Info()
    val name = IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII).nameToASCII(host, StringBuilder(), info)
    return if (info.hasErrors()) null else name.toString()
}

/** Auf jeder Sprechblase lesbar, sonst bleibt nur der Strich darunter. */
internal fun linkColor(ground: Color, ink: Color, primary: Color): Color =
    listOf(primary, Color(0xFF0B57D0), Color(0xFF9CC9FF)).firstOrNull { contrast(it, ground) >= 4.5f } ?: ink

/** Text mit antippbaren Links. Langes Drücken öffnet wie überall das Menü der Nachricht. Von allein wird nie etwas geladen. */
@Composable
fun LinkedText(text: String, ground: Color, modifier: Modifier = Modifier, onLongPress: () -> Unit) {
    val links = remember(text) { webLinks(text) }
    if (links.isEmpty()) return Text(text, modifier)
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val color = linkColor(ground, LocalContentColor.current, MaterialTheme.colorScheme.primary)
    val shown = remember(text, color) {
        buildAnnotatedString {
            append(text)
            for (link in links) addStyle(SpanStyle(color, textDecoration = TextDecoration.Underline), link.first, link.last + 1)
        }
    }
    val menu by rememberUpdatedState(onLongPress)
    val actions = links.map { text.substring(it) }.distinct().take(MOST_ACTIONS).map { link ->
        CustomAccessibilityAction(stringResource(R.string.link_action, link)) { asking = link; true }
    }
    Text(
        shown,
        modifier.semantics { customActions = actions }.testTag("links").pointerInput(text) {
            detectTapGestures(onLongPress = { menu() }) { at ->
                val now = layout ?: return@detectTapGestures
                val line = now.getLineForVerticalPosition(at.y)
                // Rechts neben einer Zeile ist nichts angetippt.
                if (at.x !in now.getLineLeft(line)..now.getLineRight(line)) return@detectTapGestures
                val place = now.getOffsetForPosition(at)
                links.firstOrNull { place in it.first..it.last + 1 }?.let { asking = text.substring(it) }
            }
        },
        onTextLayout = { layout = it },
    )
    asking?.let { LinkDialog(it) { asking = null } }
}

@Composable
private fun LinkDialog(link: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val target = remember(link) { linkTarget(link) }
    var missing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismiss, title = { Text(stringResource(R.string.link_question)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                Text(target?.url ?: link, Modifier.testTag("linkUrl"))
                if (target == null) Text(stringResource(R.string.link_broken), color = MaterialTheme.colorScheme.error)
                else Text(stringResource(R.string.link_host, target.host), Modifier.testTag("linkHost"), fontWeight = FontWeight.Bold)
                if (missing) Text(stringResource(R.string.link_no_browser), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (target != null) TextButton({
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target.url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    onDismiss()
                } catch (_: ActivityNotFoundException) {
                    missing = true
                }
            }, Modifier.testTag("linkOpen")) { Text(stringResource(R.string.place_confirm)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
