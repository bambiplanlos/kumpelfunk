package de.kumpelfunk.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Selbst vergebene Namen nach Benutzername. */
val LocalNames = staticCompositionLocalOf { emptyMap<String, String>() }

@Composable
fun nameLookup(): (String) -> String = LocalNames.current.let { names -> { names[it] ?: it } }

/** Der eigene Name für einen Kontakt, sonst der Benutzername. Beim Prüfen gehört immer der Benutzername hin. */
@Composable
fun displayName(username: String): String = LocalNames.current[username] ?: username
