package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R

const val URL_TERMS = "https://kumpelfunk.de/nutzung"
const val URL_PRIVACY = "https://kumpelfunk.de/datenschutz"
const val URL_SOURCE = "https://github.com/bambiplanlos/kumpelfunk"

@Composable
fun WelcomeScreen(onAccepted: () -> Unit) {
    var age by rememberSaveable { mutableStateOf(false) }
    var terms by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.register_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.welcome_text))
        Text(stringResource(R.string.welcome_test), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LegalLinks()
        CheckRow(age, R.string.welcome_age, "age") { age = it }
        CheckRow(terms, R.string.welcome_terms, "terms") { terms = it }
        Button(onAccepted, Modifier.fillMaxWidth(), enabled = age && terms) { Text(stringResource(R.string.welcome_next)) }
    }
}

@Composable
fun LegalLinks() {
    val links = LocalUriHandler.current
    Column {
        TextButton({ links.openUri(URL_TERMS) }) { Text(stringResource(R.string.link_terms)) }
        TextButton({ links.openUri(URL_PRIVACY) }) { Text(stringResource(R.string.link_privacy)) }
        TextButton({ links.openUri(URL_SOURCE) }) { Text(stringResource(R.string.link_source)) }
    }
}

@Composable
private fun CheckRow(checked: Boolean, text: Int, tag: String, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().testTag(tag).toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
        .padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Checkbox(checked, onCheckedChange = null)
    Text(stringResource(text))
}
