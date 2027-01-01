package de.kumpelfunk.app.data

enum class ThemeMode { AUTO, LIGHT, DARK }

/** Aufgeräumt, Kupferflöz, Jeder seine Farbe, Polarlicht, Neon. */
enum class AppStyle { TIDY, SEAM, COLORFUL, AURORA, NEON }

/** Immer dunkel, mit eigenen Farben und eigener Startseite. */
val AppStyle.glows: Boolean get() = this == AppStyle.AURORA || this == AppStyle.NEON

enum class Accent { COPPER, BLUE, GREEN, PURPLE, SLATE }

enum class ChatBackground { PLAIN, TINT, DOTS, LINES, MINE, HEAPS, GALLERY, SEAM_FISH, SMELTER, MINE_TRAIN, HAMMERS, FOREST, LAKE, MOUNTAINS, STARS, WAVES, NEON_CITY, PHOTO }

/** Gilt für Nachrichten, zusätzlich zur Schriftgröße von Android. */
enum class TextSize(val scale: Float) { SMALL(.9f), NORMAL(1f), LARGE(1.2f), HUGE(1.4f) }

/** Tempo für alle Sprachnachrichten. */
enum class VoiceSpeed(val factor: Float) {
    NORMAL(1f), FAST(1.5f), DOUBLE(2f);

    fun next() = entries[(ordinal + 1) % entries.size]
}
