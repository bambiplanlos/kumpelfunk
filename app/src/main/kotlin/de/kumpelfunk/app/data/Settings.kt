package de.kumpelfunk.app.data

import android.content.Context
import androidx.core.content.edit
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.service.NotificationDetail
import de.kumpelfunk.core.status.OwnStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ob „Nicht stören“ mit dem Ende [until] zur Zeit [now] gilt. */
internal fun isQuiet(until: Long, now: Long): Boolean =
    until == Long.MAX_VALUE || until > now && until - now <= LONGEST_QUIET

/** 8 Stunden sind die längste Wahl. Weiter voraus liegt ein Ende nur, wenn die Uhr zurückgestellt wurde. */
private const val LONGEST_QUIET = 8 * 3_600_000L + 5 * 60_000L

/** Das Ende von „Nicht stören“. [save] merkt es sich über den Neustart hinweg. */
internal class QuietEnd(stored: Long, private val save: (Long) -> Unit) {
    private val state = MutableStateFlow(stored)
    val until: StateFlow<Long> = state.asStateFlow()

    @Synchronized
    fun set(value: Long) {
        save(value)
        state.value = value
    }

    /** Ist es einmal abgelaufen, ist das Ende weg. Sonst schaltete eine zurückgestellte Uhr es noch einmal ein. */
    @Synchronized
    fun isQuiet(now: Long): Boolean {
        if (isQuiet(state.value, now)) return true
        if (state.value != 0L) set(0)
        return false
    }
}

/** Einstellungen ohne vertraulichen Inhalt. */
class Settings(context: Context, name: String = "main") {
    private val preferences = context.getSharedPreferences("settings-$name", Context.MODE_PRIVATE)
    private val lockState = MutableStateFlow(preferences.getBoolean("lock", true))
    private val screenshotState = MutableStateFlow(preferences.getBoolean("screenshots", false))

    val lockEnabled: StateFlow<Boolean> = lockState.asStateFlow()
    val allowScreenshots: StateFlow<Boolean> = screenshotState.asStateFlow()

    fun setLockEnabled(value: Boolean) {
        preferences.edit { putBoolean("lock", value) }
        lockState.value = value
    }

    fun setAllowScreenshots(value: Boolean) {
        preferences.edit { putBoolean("screenshots", value) }
        screenshotState.value = value
    }

    private val detailState = MutableStateFlow(
        NotificationDetail.entries.getOrElse(preferences.getInt("notificationDetail", 0)) { NotificationDetail.NONE },
    )
    val notificationDetail: StateFlow<NotificationDetail> = detailState.asStateFlow()

    fun setNotificationDetail(value: NotificationDetail) {
        preferences.edit { putInt("notificationDetail", value.ordinal) }
        detailState.value = value
    }

    private val callNameState = MutableStateFlow(preferences.getBoolean("callNameLocked", false))
    /** Ob auf dem Sperrbildschirm steht, wer anruft. */
    val callNameLocked: StateFlow<Boolean> = callNameState.asStateFlow()

    fun setCallNameLocked(value: Boolean) {
        preferences.edit { putBoolean("callNameLocked", value) }
        callNameState.value = value
    }

    private val reminderState = MutableStateFlow(preferences.getBoolean("meetingReminders", true))
    /** Eine Stunde vor einem Treffen, bei dem man dabei ist. */
    val meetingReminders: StateFlow<Boolean> = reminderState.asStateFlow()

    fun setMeetingReminders(value: Boolean) {
        preferences.edit { putBoolean("meetingReminders", value) }
        reminderState.value = value
    }

    /** Bis wann nach fälligen Erinnerungen gesehen wurde. Welche es waren, steht nirgends. */
    var remindersChecked: Long
        get() = preferences.getLong("remindersChecked", 0)
        set(value) = preferences.edit { putLong("remindersChecked", value) }

    private val newsState = MutableStateFlow(preferences.getLong("newsLooked", 0))
    /** Bis wann die Neuigkeiten angesehen sind. */
    val newsLooked: StateFlow<Long> = newsState.asStateFlow()

    fun setNewsLooked(value: Long) {
        preferences.edit { putLong("newsLooked", value) }
        newsState.value = value
    }

    private val mobileVideoState = MutableStateFlow(preferences.getBoolean("askMobileVideo", true))
    /** Ob vor der eigenen Kamera im Mobilfunk der Hinweis auf das Datenvolumen kommt. */
    val askMobileVideo: StateFlow<Boolean> = mobileVideoState.asStateFlow()

    fun setAskMobileVideo(value: Boolean) {
        preferences.edit { putBoolean("askMobileVideo", value) }
        mobileVideoState.value = value
    }

    private val mobileClipsState = MutableStateFlow(preferences.getBoolean("mobileClips", false))
    /** Ob Clips auch im mobilen Netz ohne Antippen laden. */
    val mobileClips: StateFlow<Boolean> = mobileClipsState.asStateFlow()

    fun setMobileClips(value: Boolean) {
        preferences.edit { putBoolean("mobileClips", value) }
        mobileClipsState.value = value
    }

    private val quiet = QuietEnd(preferences.getLong("quietUntil", 0)) { preferences.edit { putLong("quietUntil", it) } }
    /** „Nicht stören“ bis zu diesem Zeitpunkt. 0 ist aus, [Long.MAX_VALUE] bis zum Ausschalten. Ob es noch gilt, sagt [isQuiet], danach steht hier 0. */
    val quietUntil: StateFlow<Long> = quiet.until

    fun setQuietUntil(value: Long) = quiet.set(value)

    fun isQuiet(now: Long = System.currentTimeMillis()): Boolean = quiet.isQuiet(now)

    private val ownStatusState = MutableStateFlow(stored("ownStatus", OwnStatus.AUTO))
    /** Automatisch oder abwesend. Während „Nicht stören“ gilt es nicht, danach wieder. */
    val ownStatus: StateFlow<OwnStatus> = ownStatusState.asStateFlow()

    /** Beendet auch „Nicht stören“. Das kommt zuletzt, damit nie kurz die alte Auswahl gilt, siehe [followStatus]. */
    fun setOwnStatus(value: OwnStatus) {
        require(value != OwnStatus.QUIET) { "quiet has its own switch" }
        store("ownStatus", ownStatusState, value)
        quiet.set(0)
    }

    internal fun statusNow(now: Long = System.currentTimeMillis()) = statusNow(ownStatus.value, quietUntil.value, now)
    internal suspend fun followStatus(tell: (StatusNow) -> Unit) = followStatus(ownStatus, quiet, System::currentTimeMillis, tell)

    private val themeState = MutableStateFlow(stored("theme", ThemeMode.AUTO))
    private val accentState = MutableStateFlow(stored("accent", Accent.COPPER))
    private val styleState = MutableStateFlow(stored("style", AppStyle.SEAM))
    private val backgroundState = MutableStateFlow(stored("chatBackground", ChatBackground.PLAIN))
    private val textSizeState = MutableStateFlow(stored("textSize", TextSize.NORMAL))
    val themeMode: StateFlow<ThemeMode> = themeState.asStateFlow()
    val accent: StateFlow<Accent> = accentState.asStateFlow()
    val style: StateFlow<AppStyle> = styleState.asStateFlow()
    /** Nur noch die Auswahl aus Versionen vor 1.6, seitdem gilt [Wallpapers]. */
    val chatBackground: StateFlow<ChatBackground> = backgroundState.asStateFlow()
    val textSize: StateFlow<TextSize> = textSizeState.asStateFlow()

    fun setThemeMode(value: ThemeMode) = store("theme", themeState, value)
    fun setAccent(value: Accent) = store("accent", accentState, value)
    fun setStyle(value: AppStyle) = store("style", styleState, value)
    fun setChatBackground(value: ChatBackground) = store("chatBackground", backgroundState, value)
    fun setTextSize(value: TextSize) = store("textSize", textSizeState, value)

    private val voiceSpeedState = MutableStateFlow(stored("voiceSpeed", VoiceSpeed.NORMAL))
    val voiceSpeed: StateFlow<VoiceSpeed> = voiceSpeedState.asStateFlow()
    fun setVoiceSpeed(value: VoiceSpeed) = store("voiceSpeed", voiceSpeedState, value)

    /** Ein Wert aus einer anderen App-Version, den es hier nicht gibt, wird zum Standard. */
    private inline fun <reified T : Enum<T>> stored(key: String, default: T): T {
        val name = preferences.getString(key, null)
        return enumValues<T>().firstOrNull { it.name == name } ?: default
    }

    private fun <T : Enum<T>> store(key: String, state: MutableStateFlow<T>, value: T) {
        preferences.edit { putString(key, value.name) }
        state.value = value
    }

    private val lastBackupState = MutableStateFlow(preferences.getLong("lastBackup", 0))
    private val backupReminderState = MutableStateFlow(preferences.getBoolean("backupReminder", false))
    private val backupSnoozeState = MutableStateFlow(preferences.getLong("backupSnooze", 0))

    /** Zeitpunkt der letzten Sicherung, 0 ohne. */
    val lastBackup: StateFlow<Long> = lastBackupState.asStateFlow()
    val backupReminder: StateFlow<Boolean> = backupReminderState.asStateFlow()
    val backupSnooze: StateFlow<Long> = backupSnoozeState.asStateFlow()

    fun setLastBackup(value: Long) {
        preferences.edit { putLong("lastBackup", value) }
        lastBackupState.value = value
    }

    fun setBackupReminder(value: Boolean) {
        preferences.edit { putBoolean("backupReminder", value) }
        backupReminderState.value = value
    }

    /** Bis dahin nicht mehr erinnern. */
    fun setBackupSnooze(until: Long) {
        preferences.edit { putLong("backupSnooze", until) }
        backupSnoozeState.value = until
    }

    /** Nutzungsbedingungen und Datenschutz zugestimmt, mindestens 16. */
    var consented: Boolean
        get() = preferences.getBoolean("consented", false)
        set(value) = preferences.edit { putBoolean("consented", value) }

    var notificationsAsked: Boolean
        get() = preferences.getBoolean("notificationsAsked", false)
        set(value) = preferences.edit { putBoolean("notificationsAsked", value) }

    var pushToken: String
        get() = preferences.getString("pushToken", null).orEmpty()
        set(value) = preferences.edit { putString("pushToken", value) }

    /** Konto und Kennung, die der Server zuletzt bekommen hat. */
    var uploadedPushToken: String
        get() = preferences.getString("uploadedPushToken", null).orEmpty()
        set(value) = preferences.edit { putString("uploadedPushToken", value) }

    /** Änderbar nur in der Entwicklerversion. */
    var serverUrl: String
        get() = preferences.getString("serverUrl", null)?.takeIf { BuildConfig.DEBUG } ?: BuildConfig.DEFAULT_SERVER
        set(value) = preferences.edit { putString("serverUrl", value.trim().trimEnd('/')) }
}
