package de.kumpelfunk.app.data

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.app.ui.plainJpeg
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.After
import org.junit.Test

class WallpapersTest {
    private val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "wallpaper-test")
    private fun open(old: ChatBackground = ChatBackground.DOTS) = Wallpapers(EncryptedImageFiles(dir, ByteArray(32) { 7 })) { old }

    @After
    fun after() { dir.deleteRecursively() }

    @Test
    fun bleibtErhaltenUndVerraetNichts() {
        assertEquals(Wallpaper(ChatBackground.DOTS), open().of("kontakt-7431"), "Auswahl aus älteren Versionen")
        open().set("kontakt-7431", Wallpaper(ChatBackground.PHOTO, dim = 30), plainJpeg(Color.BLUE))
        open().set(null, Wallpaper(ChatBackground.WAVES))
        val again = open()
        val own = again.of("kontakt-7431")
        assertEquals(ChatBackground.PHOTO to 30, own.background to own.dim)
        assertNotNull(again.load(own.photo!!))
        assertEquals(ChatBackground.WAVES, again.of("anderer").background)
        for (file in dir.listFiles()!!) {
            assertFalse("kontakt-7431" in file.name)
            assertFalse("kontakt-7431" in String(file.readBytes(), Charsets.ISO_8859_1))
        }
    }

    @Test
    fun altesFotoVerschwindetErstWennEsNiemandMehrZeigt() {
        val walls = open()
        walls.set(null, Wallpaper(ChatBackground.PHOTO), plainJpeg(Color.BLUE))
        val shared = walls.of(null)
        walls.set("bob", shared.copy(dim = 60))
        walls.set(null, Wallpaper(ChatBackground.LAKE))
        assertNotNull(open().load(shared.photo!!))
        walls.set("bob", Wallpaper(ChatBackground.PHOTO), plainJpeg(Color.RED))
        assertNull(open().load(shared.photo!!))
        assertEquals(2, dir.listFiles()!!.size, "Verzeichnis und ein Foto")
    }

    @Test
    fun beschaedigteAblageStoertNicht() {
        open().set(null, Wallpaper(ChatBackground.LAKE))
        File(dir, "index").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(ChatBackground.DOTS, open().of(null).background)
    }
}
