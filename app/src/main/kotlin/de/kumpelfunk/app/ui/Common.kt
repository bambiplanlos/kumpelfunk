package de.kumpelfunk.app.ui

import androidx.compose.ui.window.SecureFlagPolicy
import de.kumpelfunk.app.data.AppStyle
import androidx.compose.ui.graphics.Shape
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.border
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.InvalidImageException
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.client.ContactException
import de.kumpelfunk.core.client.ImageTooLargeException
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.wire.ErrorCodes
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import de.kumpelfunk.app.data.BackupFileException
import de.kumpelfunk.core.backup.BackupUnreadableException
import de.kumpelfunk.core.backup.NotABackupException
import de.kumpelfunk.app.video.InvalidVideoException
import de.kumpelfunk.core.media.UncleanVideoException
import de.kumpelfunk.core.client.VideoTooLargeException
import de.kumpelfunk.core.client.NoInvitationException
import de.kumpelfunk.core.moments.MomentException
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

@StringRes
fun errorText(error: Exception): Int = when (error) {
    is IOException -> R.string.error_offline
    is InvalidImageException -> R.string.error_invalid_image
    is InvalidVideoException -> R.string.error_invalid_video
    is UncleanVideoException -> R.string.error_unclean_video
    is VideoTooLargeException -> R.string.error_video_too_large
    is ImageTooLargeException -> R.string.error_image_too_large
    is BackupFileException -> R.string.error_backup_file
    is BackupUnreadableException -> R.string.error_backup_code
    is NotABackupException -> R.string.error_no_backup
    is ContactException -> when (error.reason) {
        ContactException.Reason.INVALID_NAME -> R.string.error_invalid_name
        ContactException.Reason.OWN_NAME -> R.string.error_own_name
        ContactException.Reason.UNKNOWN_USER -> R.string.error_unknown_user
        ContactException.Reason.KEY_MISMATCH -> R.string.error_key_mismatch
    }
    is MomentException -> when (error.reason) {
        MomentException.Reason.NOBODY -> R.string.moment_nobody
        MomentException.Reason.TOO_MANY -> if (error.clip) R.string.clip_too_many else R.string.moment_too_many
        MomentException.Reason.TOO_MANY_TODAY -> R.string.clip_too_many_day
        MomentException.Reason.UNAVAILABLE -> if (error.clip) R.string.clip_unavailable_server else R.string.moment_unavailable_server
    }
    is NoInvitationException -> R.string.invite_not_invitation
    is ApiRejected -> when {
        error.code == ErrorCodes.NAME_TAKEN -> R.string.error_name_taken
        error.code == ErrorCodes.INVITES_OFF -> R.string.invite_off
        error.code == ErrorCodes.BAD_INVITE -> R.string.error_bad_invite
        error.status == 429 -> R.string.error_too_many
        else -> R.string.error_generic
    }
    else -> R.string.error_generic
}

/** Eine Aufgabe im Hintergrund, die weiterläuft, wenn das Handy gedreht wird. */
class TaskViewModel : ViewModel() {
    data class State(val busy: Boolean = false, @param:StringRes val error: Int? = null, val result: String? = null)

    val state = MutableStateFlow(State())
    private var job: Job? = null

    fun start(task: suspend () -> String) {
        if (state.value.busy) return
        state.value = State(busy = true)
        job = viewModelScope.launch(Dispatchers.IO) {
            val end = try {
                State(result = task())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State(error = errorText(e))
            }
            // Abgebrochenes meldet sich nicht mehr, auch wenn es sich nicht unterbrechen ließ.
            ensureActive()
            state.value = end
        }
    }

    fun cancel() {
        job?.cancel()
        reset()
    }

    fun reset() { state.value = State() }
}

@Composable
fun BackButton(onClick: () -> Unit) = IconButton(onClick) {
    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
}

/** Ein Emoji besteht aus mehreren Zeichen und darf nicht zerschnitten werden. */
private fun firstLetter(name: String) = if (name.isEmpty()) "" else String(Character.toChars(name.codePointAt(0))).uppercase()

/** [user] ist der Benutzername, dessen Bild erscheint. null bei Gruppen, denn die können heißen wie ein Kontakt. */
@Composable
fun Avatar(name: String, size: Dp = 46.dp, user: String? = name, verified: Boolean = false, ring: Color? = null) = Box {
    val shape = if (LocalStyle.current == AppStyle.COLORFUL) RoundedCornerShape(size * .39f) else CircleShape
    AvatarPicture(name, size, user, shape, if (ring == null) Modifier else Modifier.border(2.dp, ring, shape))
    if (verified) Icon(
        Icons.Default.CheckCircle, stringResource(R.string.verified),
        Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(size * .4f).background(MaterialTheme.colorScheme.surface, CircleShape).padding(1.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun AvatarPicture(name: String, size: Dp, user: String?, shape: Shape, modifier: Modifier) = Box(
    modifier.size(size).clip(shape).background(avatarColor(user ?: name)).clearAndSetSemantics { testTag = "avatar/$name" },
    contentAlignment = Alignment.Center,
) {
    user?.let { profilePictureOf(it) }?.let {
        Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        return@Box
    }
    Text(
        firstLetter(user?.let { displayName(it) } ?: name), color = Color.White, fontWeight = FontWeight.SemiBold,
        // Wächst mit dem Kreis, nicht mit der Android-Schrift, sonst liefe der Buchstabe über den Rand.
        fontSize = with(LocalDensity.current) { (size * .42f).toSp() },
    )
}

/** Erklärt eine leere Liste. */
@Composable
fun Hint(title: String, text: String? = null) = Column(
    Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    if (text != null) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** Nur sichtbar, wenn etwas nicht stimmt. */
@Composable
fun ConnectionBanner(container: AppContainer) {
    val state by container.client.connection.collectAsStateWithLifecycle()
    val text = when (state) {
        ConnectionState.OFFLINE -> R.string.offline_banner
        ConnectionState.ACCOUNT_REVOKED -> R.string.revoked_banner
        else -> return
    }
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) {
        val scope = rememberCoroutineScope()
        ConfirmDialog(
            stringResource(R.string.reset_question), stringResource(R.string.reset_explain), R.string.reset_confirm,
            onDismiss = { asking = false },
        ) { scope.launch(Dispatchers.IO + NonCancellable) { container.resetAccount() } }
    }
    if (state == ConnectionState.ACCOUNT_REVOKED) {
        Button({ asking = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.reset_button))
        }
    }
    Text(
        stringResource(text),
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onErrorContainer,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

/**
 * Schwarzes Fenster über den ganzen Bildschirm. Ab Android 15 rechnet Compose mit der vollen Höhe, Android hält das
 * Fenster aber zwischen den Leisten. Der untere Rand wäre dann abgeschnitten, also darf es dort unter die Leisten.
 * Nur die Größe zu setzen reicht nicht, die überschreibt Compose bei jedem Layout.
 */
@Composable
fun FullScreenDialog(onClose: () -> Unit, dismissOnClickOutside: Boolean = true, secure: Boolean = false, content: @Composable () -> Unit) {
    val full = Build.VERSION.SDK_INT >= 35
    Dialog(onClose, DialogProperties(dismissOnClickOutside = dismissOnClickOutside, securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit, usePlatformDefaultWidth = false, decorFitsSystemWindows = !full)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (full) SideEffect {
            window?.attributes = window?.attributes?.apply {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
        }
        content()
    }
}
