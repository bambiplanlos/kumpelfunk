package de.kumpelfunk.app.ui

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.kumpelfunk.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Die fremden Bausteine und ihre Lizenztexte. Sehr lang, deshalb absatzweise. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { context.assets.open("licenses.txt").bufferedReader().use { it.readText() }.replace("\r\n", "\n").split("\n\n") }
    }
    Scaffold(topBar = { TopAppBar({ Text(stringResource(R.string.licenses)) }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().testTag("licenses")) {
            items(paragraphs) {
                val title = it.startsWith("=== ")
                Text(
                    if (title) it.trim('=', ' ') else it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = if (title) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Ab Android 14 kann man Anrufe im Vollbild sperren. Dann klingelt es nur als Mitteilung. */
@SuppressLint("InlinedApi")
@Composable
fun FullScreenCallSetting() {
    val context = LocalContext.current
    fun check() = Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    var allowed by remember { mutableStateOf(check()) }
    LifecycleResumeEffect(Unit) {
        allowed = check()
        onPauseOrDispose { }
    }
    FullScreenCallHint(allowed) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + context.packageName)))
    }
}

@Composable
fun FullScreenCallHint(allowed: Boolean, onOpen: () -> Unit) {
    if (allowed) return
    GroupDivider()
    ActionRow(painterResource(R.drawable.ic_videocam), stringResource(R.string.call_full_screen), stringResource(R.string.call_full_screen_hint), onClick = onOpen)
}
