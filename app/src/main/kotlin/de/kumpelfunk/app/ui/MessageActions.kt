package de.kumpelfunk.app.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.kumpelfunk.app.R
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage

/** Was beide Seiten haben. Auf eine nie angekommene Nachricht könnte das Gegenüber nichts beziehen. */
fun canAnswer(message: StoredMessage) = message.state != MessageState.NOT_DELIVERED &&
    (message.content is Content.Text || message.content is Content.Attachment)

/** null bei [onReply] und [onReact] heißt: hier nicht möglich, zum Beispiel weil der Kontakt blockiert ist. */
@Composable
fun MessageMenu(
    open: Boolean, onClose: () -> Unit, own: String?, onReact: ((String) -> Unit)?, onReply: (() -> Unit)?, onCopy: (() -> Unit)?,
    onDelete: () -> Unit,
) = DropdownMenu(open, onClose) {
    if (onReact != null) Row(Modifier.padding(horizontal = 8.dp)) {
        for (emoji in Content.REACTIONS) {
            val label = stringResource(R.string.react_with, emoji)
            val chosen = emoji == own
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .clickable { onClose(); onReact(emoji) }
                    .semantics { contentDescription = label; selected = chosen },
                Alignment.Center,
            ) {
                // Feste Größe: Bei sehr großer Schrift passten sonst nicht alle sechs nebeneinander.
                val size = with(LocalDensity.current) { 24.dp.toSp() }
                Text(emoji, Modifier.clearAndSetSemantics {}, fontSize = size, lineHeight = size * 1.2f)
            }
        }
    }
    if (onReply != null) DropdownMenuItem(
        { Text(stringResource(R.string.reply)) }, { onClose(); onReply() },
        leadingIcon = { Icon(painterResource(R.drawable.ic_reply), null) },
    )
    if (onCopy != null) DropdownMenuItem(
        { Text(stringResource(R.string.copy)) }, { onClose(); onCopy() },
        leadingIcon = { Icon(painterResource(R.drawable.ic_copy), null) },
    )
    DropdownMenuItem(
        { Text(stringResource(R.string.delete)) }, { onClose(); onDelete() },
        leadingIcon = { Icon(Icons.Default.Delete, null) },
    )
}

/** Die Rückfrage vor dem Löschen. [forEveryone]: Es ist eine eigene Nachricht, die man noch zurücknehmen kann. */
@Composable
fun DeleteDialog(forEveryone: Boolean, onMine: () -> Unit, onAll: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.delete)) },
    text = if (forEveryone) ({ Text(stringResource(R.string.delete_hint)) }) else null,
    // Untereinander, denn nebeneinander passen die drei auf kein Handy.
    confirmButton = {
        Column(horizontalAlignment = Alignment.End) {
            if (forEveryone) TextButton({ onDismiss(); onAll() }) { Text(stringResource(R.string.delete_all)) }
            TextButton({ onDismiss(); onMine() }) { Text(stringResource(R.string.delete_mine)) }
            TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    },
)

@Composable
fun SwipeToReply(onReply: (() -> Unit)?, content: @Composable () -> Unit) {
    val limit = with(LocalDensity.current) { 56.dp.toPx() }
    val start = 8.dp
    var offset by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().draggable(
            rememberDraggableState { offset = (offset + it).coerceIn(0f, limit * 1.4f) }, Orientation.Horizontal,
            enabled = onReply != null,
            onDragStopped = {
                if (offset >= limit) onReply?.invoke()
                animate(offset, 0f) { value, _ -> offset = value }
            },
        ),
        Alignment.CenterStart,
    ) {
        if (offset > 0f) Icon(
            painterResource(R.drawable.ic_reply), null,
            // Nur im Streifen, den die Nachricht frei gemacht hat, sonst schiene der Pfeil durch die Sprechblase.
            Modifier.align(AbsoluteAlignment.CenterLeft).absolutePadding(left = start).graphicsLayer { alpha = (offset / limit).coerceIn(0f, 1f) }
                .drawWithContent { clipRect(right = (offset - start.toPx()).coerceAtLeast(0f)) { this@drawWithContent.drawContent() } },
            tint = MaterialTheme.colorScheme.primary,
        )
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = offset }) { content() }
    }
}

/** [message] ist null, wenn die Nachricht auf diesem Handy nicht (mehr) da ist. */
@Composable
fun Quote(message: StoredMessage?, ink: Color, modifier: Modifier = Modifier) {
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.haloBacking(2.dp).width(3.dp).fillMaxHeight().clip(CircleShape).background(ink))
        Column(Modifier.halo()) {
            if (message != null) Text(
                if (message.outgoing) stringResource(R.string.you) else displayName(message.sender ?: message.chat), color = ink, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
            )
            Text(
                when (val content = message?.content) {
                    is Content.Text -> shortText(LocalContext.current, content)
                    is Content.Once -> onceText(LocalContext.current, content)
                    is Content.Image -> stringResource(R.string.chats_photo)
                    is Content.Video -> stringResource(R.string.chats_video)
                    is Content.Voice -> stringResource(R.string.chats_voice)
                    Content.Deleted -> stringResource(R.string.message_deleted)
                    else -> stringResource(R.string.quote_gone)
                },
                color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Steht über dem Eingabefeld, solange eine Antwort vorbereitet wird. */
@Composable
fun ReplyBar(message: StoredMessage, onCancel: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Quote(message, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f).testTag("reply"))
        IconButton(onCancel) { Icon(Icons.Default.Close, stringResource(R.string.reply_cancel)) }
    }

/** Unter der Sprechblase. Antippen öffnet dasselbe Menü wie langes Drücken. */
@Composable
fun ReactionChip(reactions: Reactions, onOpen: () -> Unit) {
    val parts = listOfNotNull(reactions.own?.let { stringResource(R.string.reaction_own, it) }) +
        reactions.others.map { (name, emoji) -> stringResource(R.string.reaction_other, displayName(name), emoji) }
    val text = (reactions.others.values + listOfNotNull(reactions.own)).groupingBy { it }.eachCount().entries
        .sortedByDescending { it.value }.joinToString(" ") { (emoji, count) -> if (count > 1) "$emoji $count" else emoji }
    Text(
        text,
        Modifier.padding(top = 2.dp).clip(RoundedCornerShape(12.dp)).background(incomingBubble(MaterialTheme.colorScheme))
            .clickable(onClick = onOpen).padding(horizontal = 8.dp, vertical = 3.dp)
            .clearAndSetSemantics {
                contentDescription = parts.joinToString(", ")
                onClick { onOpen(); true }
            },
        color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp,
    )
}
