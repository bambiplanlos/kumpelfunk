package de.kumpelfunk.app.data

import android.content.Context
import androidx.core.content.edit
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.service.NotificationDetail
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val mobileVideoState = MutableStateFlow(preferences.getBoolean("askMobileVideo", true))
    /** Ob vor der eigenen Kamera im Mobilfunk der Hinweis auf das Datenvolumen kommt. */
    val askMobileVideo: StateFlow<Boolean> = mobileVideoState.asStateFlow()

    fun setAskMobileVideo(value: Boolean) {
        preferences.edit { putBoolean("askMobileVideo", value) }
        mobileVideoState.value = value
    }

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
