# Nur für die Gerätetests im Prüf-Build: Die Tests rufen diese Teile direkt auf, R8 sieht das nicht.
# Umbenannt und optimiert wird trotzdem. Nie in die Store-Version übernehmen.
-keep,allowobfuscation,allowoptimization class de.kumpelfunk.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.** { *; }
-keep class com.google.common.util.concurrent.** { *; }
# VerifyTest liest den QR-Code aus einem Bild, die App nur über die Kamera.
-keep class com.google.zxing.** { *; }
# SqlKumpelfunkStoreTest legt eine Datenbank aus Version 1.1 an.
-keep class net.zetetic.database.** { *; }
-dontwarn **
