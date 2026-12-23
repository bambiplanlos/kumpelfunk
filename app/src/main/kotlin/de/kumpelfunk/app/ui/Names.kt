package de.kumpelfunk.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Was statt der Kennung zu zeigen ist: der selbst vergebene Name, sonst der, den sich die Person gab. */
val LocalNames = staticCompositionLocalOf { emptyMap<String, String>() }

@Composable
fun nameLookup(): (String) -> String = LocalNames.current.let { names -> { names[it] ?: it } }

@Composable
fun displayName(username: String): String = LocalNames.current[username] ?: username
