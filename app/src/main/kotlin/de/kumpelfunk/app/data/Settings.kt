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
