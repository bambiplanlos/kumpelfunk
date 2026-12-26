package de.kumpelfunk.app.data

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import org.junit.After
import org.junit.Test

class WriteAtomicallyTest {
    private val dir: File = createTempDirectory("atomar").toFile()

    @After
    fun after() { dir.deleteRecursively() }

    @Test
    fun schreibtAllesAufEinmal() {
        val file = File(dir, "datei")
        file.writeAtomically(byteArrayOf(1, 2))
        assertContentEquals(byteArrayOf(1, 2), file.readBytes())
    }

    /** Verschwindet die halbe Datei oder lässt sich nicht umbenennen, ist das ein Fehler, den die Aufrufer kennen. */
    @Test
    fun gescheitertesUmbenennenIstEinDateifehler() {
        val target = File(dir, "datei")
        File(target, "inhalt").apply { parentFile!!.mkdirs() }.writeText("belegt")
        assertFailsWith<IOException> { target.writeAtomically(byteArrayOf(1)) }
    }
}
