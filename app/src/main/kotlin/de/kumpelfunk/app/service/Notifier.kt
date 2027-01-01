package de.kumpelfunk.app.service

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Plan
import de.kumpelfunk.app.ui.MainActivity
import de.kumpelfunk.app.ui.callNotice
import de.kumpelfunk.app.ui.groupNotice
import de.kumpelfunk.app.ui.meetingClock
import de.kumpelfunk.app.ui.meetingText
import de.kumpelfunk.app.ui.timerNotice
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.StoredMessage

enum class NotificationDetail { NAME_AND_TEXT, NAME, NONE }

/** Name und Text entstehen erst hier auf dem Handy. Auf dem gesperrten Bildschirm steht nur „Neue Nachricht“. */
class Notifier(
    private val context: Context,
    private val allowed: () -> Boolean = { NotificationManagerCompat.from(context).areNotificationsEnabled() },
    private val revealingLockScreen: () -> Boolean = { isRevealingLockScreen(context) },
    /** Was über dem Chat steht: der Name des Kontakts oder der Name der Gruppe. */
    private val title: (chat: String) -> String = { it },
    /** Versteckte Chats melden sich nur mit „Neue Nachricht“, und Antippen öffnet nur die App. */
    private val hidden: (chat: String) -> Boolean = { false },
    /** „Nicht stören“: Alles erscheint ohne Ton und Vibration. */
    private val quiet: () -> Boolean = { false },
    private val detail: () -> NotificationDetail,
) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    /** Zeigt alle ungelesenen Nachrichten eines Chats oder entfernt die Benachrichtigung, wenn es keine gibt. */
    @SuppressLint("MissingPermission") // allowed() prüft genau das.
    fun update(chat: String, unread: List<StoredMessage>, silent: Boolean = false) {
        if (unread.isEmpty()) return manager.cancel(chat, MESSAGE_ID)
        if (!allowed()) return
        val secret = hidden(chat)
        val level = if (secret || revealingLockScreen()) NotificationDetail.NONE else detail()
        val builder = base(if (level == NotificationDetail.NONE) null else title(chat), chat.takeIf { !secret })
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(base(null, null).build())
            .setSilent(silent || quiet())
        if (level == NotificationDetail.NAME_AND_TEXT) {
            val style = NotificationCompat.MessagingStyle(Person.Builder().setName(context.getString(R.string.me)).build())
            if (Group.idOf(chat) != null) style.setConversationTitle(title(chat)).setGroupConversation(true)
            for (message in unread.takeLast(MAX_LINES)) {
                // Wer versteckt ist, dessen Treffen und Antworten stehen auch in einer sichtbaren Gruppe nur im Chat.
                val shy = message.sender?.let(hidden) == true && ((message.content as? Content.Text)?.meeting != null || (message.content as? Content.Reaction)?.answer != null)
                val name = message.sender?.takeUnless { shy } ?: chat
                style.addMessage(if (shy) context.getString(R.string.notification_message) else text(message), message.timestamp, Person.Builder().setName(title(name)).setKey(name).build())
            }
            builder.setStyle(style)
        }
        manager.cancel(null, MESSAGE_ID)
        manager.notify(chat, MESSAGE_ID, builder.build())
    }

    /** Nach dem Entsperren: Jetzt dürfen Name und Text erscheinen, ohne dass es noch einmal klingelt. */
    fun refresh(unread: (chat: String) -> List<StoredMessage>) {
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications
        for (chat in shown.filter { it.id == MESSAGE_ID }.mapNotNull { it.tag }) update(chat, unread(chat), silent = true)
    }

    /** Es wartet etwas, konnte aber noch nicht abgeholt werden. */
    @SuppressLint("MissingPermission")
    fun showGeneric() { if (allowed()) manager.notify(null, MESSAGE_ID, base(null, null).setSilent(quiet()).build()) }

    /** Wer es ist, steht erst in der App: Den Namen hat sich jemand Unbekanntes ausgesucht. */
    @SuppressLint("MissingPermission")
    fun showRequest(username: String) {
        if (!allowed()) return
        manager.notify(username, REQUEST_ID, base(null, null).setContentText(context.getString(R.string.request_notification)).setSilent(quiet()).build())
    }

    /** Ersetzt eine Anfrage derselben Person, die vielleicht noch dasteht. */
    @SuppressLint("MissingPermission")
    fun showJoined(username: String) {
        if (!allowed()) return
        manager.notify(username, REQUEST_ID, base(null, null).setContentText(context.getString(R.string.joined_notification)).setSilent(quiet()).build())
    }

    /**
     * Genau diese Erinnerungen stehen danach noch da, der Rest verschwindet. Nur die in [due] erscheinen neu und melden
     * sich, die anderen werden höchstens still erneuert.
     */
    @SuppressLint("MissingPermission")
    fun showReminders(valid: List<Plan>, due: List<Plan>, silent: (Plan) -> Boolean, vanishing: (Plan) -> Boolean) {
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id == REMINDER_ID }.mapNotNull { it.tag }.toSet()
        for (tag in shown - valid.map { it.tag }.toSet()) manager.cancel(tag, REMINDER_ID)
        if (!allowed()) return
        for (plan in valid) {
            val new = plan in due
            if (!new && plan.tag !in shown) continue
            val level = if (hidden(plan.chat) || revealingLockScreen()) NotificationDetail.NONE else detail()
            val builder = base(if (level == NotificationDetail.NONE) null else plan.title, plan.chat)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(base(null, null).build())
                .setSilent(!new || silent(plan) || quiet()).setCategory(NotificationCompat.CATEGORY_EVENT)
                // Nach dem Beginn hat sie sich erledigt.
                .setTimeoutAfter((plan.meeting.at - System.currentTimeMillis()).coerceAtLeast(1))
            if (level == NotificationDetail.NAME) builder.setContentText(context.getString(R.string.meeting_reminder_soon))
            if (level == NotificationDetail.NAME_AND_TEXT) builder.setContentText(
                if (vanishing(plan)) context.getString(R.string.meeting_reminder_soon)
                else listOf(meetingClock(plan.meeting.at), plan.meeting.title, plan.meeting.place).filter { it.isNotEmpty() }.joinToString(", "),
            )
            manager.notify(plan.tag, REMINDER_ID, builder.build())
        }
    }

    /** Mit Zeit, damit eine Verschiebung eine neue Erinnerung ist. */
    private val Plan.tag get() = "$chat $id ${meeting.at}"

    fun clearRequest(username: String) = manager.cancel(username, REQUEST_ID)

    fun clearGeneric() = manager.cancel(null, MESSAGE_ID)

    fun clearAll() = manager.cancelAll()

    private fun text(message: StoredMessage): String = when (val content = message.content) {
        // Mit eingeschaltetem Benachrichtigungsverlauf überlebte der Text sonst die Nachricht.
        is Content.Text -> if (content.expiresAfter != null) context.getString(R.string.notification_message) else (content.meeting?.let { meetingText(context, it) } ?: content.text).take(MAX_TEXT)
        is Content.Image -> context.getString(R.string.chats_photo)
        is Content.Video -> context.getString(R.string.chats_video)
        is Content.Voice -> context.getString(R.string.chats_voice)
        is Content.Timer -> timerNotice(context, title(message.chat), message.outgoing, content.seconds)
        is Content.Reaction -> if (content.answer != null) context.getString(if (content.answer?.going == true) R.string.meeting_going_notification else R.string.meeting_not_notification)
        else context.getString(R.string.reacted, content.emoji.orEmpty())
        is Content.GroupNotice -> groupNotice(context, message, content, title)
        is Content.CallNotice -> callNotice(context, message.outgoing, content)
        is Content.InGroup, is Content.GroupState, Content.GroupLeave,
        Content.Unknown -> context.getString(R.string.message_unknown)
        Content.Deleted -> context.getString(R.string.message_deleted)
        null -> context.getString(R.string.message_undecryptable)
    }

    private fun base(title: String?, chat: String?): NotificationCompat.Builder {
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_CHAT, chat)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title ?: context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notification_message))
            .setContentIntent(PendingIntent.getActivity(context, chat.hashCode(), open, flags))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
    }

    companion object {
        const val MESSAGE_ID = 2
        const val REQUEST_ID = 3
        const val REMINDER_ID = 4
        private const val CHANNEL = "messages"
        private const val MAX_LINES = 6
        private const val MAX_TEXT = 500

        /** Gesperrt, und Android ist so eingestellt, dass es dort auch vertrauliche Inhalte zeigt. */
        private fun isRevealingLockScreen(context: Context): Boolean =
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
                Settings.Secure.getInt(context.contentResolver, "lock_screen_allow_private_notifications", 1) == 1
    }
}
