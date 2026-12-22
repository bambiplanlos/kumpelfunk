package de.kumpelfunk.app.ui

import androidx.compose.ui.text.AnnotatedString
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class BackupTest {
    private val day = 86_400_000L

    @Test
    fun erinnertNachDreissigTagen() {
        assertFalse(backupDue(false, 0, 0, 100 * day))
        assertTrue(backupDue(true, 0, 0, 100 * day))
        assertFalse(backupDue(true, 71 * day, 0, 100 * day))
        assertTrue(backupDue(true, 70 * day, 0, 100 * day))
        assertFalse(backupDue(true, 70 * day, 101 * day, 100 * day))
    }

    @Test
    fun schreibmarkeBleibtBeiIhrerZiffer() {
        for (length in 0..30) {
            val shown = CodeGroups.filter(AnnotatedString("1".repeat(length)))
            for (offset in 0..length) {
                val there = shown.offsetMapping.originalToTransformed(offset)
                assertTrue(there <= shown.text.length)
                assertEquals(offset, shown.offsetMapping.transformedToOriginal(there))
            }
            for (offset in 0..shown.text.length) assertTrue(shown.offsetMapping.transformedToOriginal(offset) in 0..length)
        }
    }
}
