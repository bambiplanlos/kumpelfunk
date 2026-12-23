# SQLCipher, Ktor, Firebase und die Serialisierung bringen ihre Regeln selbst mit.

# Die Regeln von libsignal 0.110.0 haben eine Lücke: Der native Teil sucht Methoden wie loadSession mit genauer
# Signatur, R8 darf die Typen darin aber umbenennen. Dann scheitert jede Verschlüsselung (LiveServerTest).
-keepclassmembers,includedescriptorclasses @org.signal.libsignal.internal.CalledFromNative interface org.signal.libsignal.** { *; }
-keep,includedescriptorclasses class org.signal.libsignal.protocol.** { *; }

# WebRTC bringt keine Regeln mit. Der native Teil sucht seine Java-Klassen und Methoden nach Namen.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
# Fehlt in der Bibliothek. Nur JniZero.setJniClassLoader() bräuchte sie, und das ruft niemand auf.
-dontwarn org.jni_zero.JniZeroJni

# Fehlerberichte bleiben mit der Zuordnungsdatei lesbar.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
