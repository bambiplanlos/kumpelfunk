package de.kumpelfunk.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import de.kumpelfunk.app.KumpelfunkApp

/**
 * Nimmt Text aus dem Teilen-Menü anderer Apps an und gibt ihn an die eine echte Seite weiter. Er wandert nur durch den Arbeitsspeicher,
 * denn was in einem Auftrag an Android steht, merkt sich das System.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedText(intent)?.let {
            (application as KumpelfunkApp).shared.value = it
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}

private const val MAX_SHARED = 50_000

internal fun sharedText(intent: Intent): String? =
    if (intent.action != Intent.ACTION_SEND) null
    else intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.take(MAX_SHARED)?.takeIf { it.isNotEmpty() }
