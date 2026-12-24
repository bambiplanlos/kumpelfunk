package de.kumpelfunk.app.data

enum class ThemeMode { AUTO, LIGHT, DARK }

/** Aufgeräumt, Kupferflöz, Jeder seine Farbe. */
enum class AppStyle { TIDY, SEAM, COLORFUL }

enum class Accent { COPPER, BLUE, GREEN, PURPLE, SLATE }

enum class ChatBackground { PLAIN, TINT, DOTS, LINES, MINE, FOREST, LAKE, MOUNTAINS, STARS, WAVES, PHOTO }

/** Gilt für Nachrichten, zusätzlich zur Schriftgröße von Android. */
enum class TextSize(val scale: Float) { SMALL(.9f), NORMAL(1f), LARGE(1.2f), HUGE(1.4f) }
