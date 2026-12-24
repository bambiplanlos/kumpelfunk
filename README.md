# Kumpelfunk

Messenger für Android mit eigenem Server und Ende-zu-Ende-Verschlüsselung (libsignal).
Ohne Telefonnummer, Werbung und Tracking. **Testversion, nicht unabhängig geprüft.**

## Voraussetzungen

JDK 21 (`JAVA_HOME` darauf setzen), Android SDK 36 und NDK 27.2 (Pfad in `local.properties`).

## Server

Der Server lauscht nur auf `127.0.0.1:8080`, davor steht Caddy mit einem Zertifikat von Let's Encrypt.
`deploy/deploy.sh` bringt Server und Webseite auf den Rechner, der unter `ssh kumpelfunk` erreichbar ist.
Dort liegen die Daten in `/var/lib/kumpelfunk` und die Dienstkonto-Datei von Firebase in `/etc/kumpelfunk/firebase.json`.

```bash
ssh kumpelfunk kumpelfunk invite 15 30     # Einladungscode für 15 Personen, 30 Tage
ssh kumpelfunk kumpelfunk inviting operator # Einladen in der App nur noch für Konten ohne Grenze, "all" wieder für alle. Verteilte Codes gelten weiter, auch die gesperrter Konten
ssh kumpelfunk kumpelfunk unlimited KENNUNG on # Dieses Konto lädt ohne Grenze ein
ssh kumpelfunk kumpelfunk revoke <name>    # Konto sperren, Name wird frei
```

### Sprach- und Videoanrufe

Gespräche laufen über [coturn](https://github.com/coturn/coturn) auf demselben Rechner, die Vorlagen liegen in `deploy/turn`.
`deploy.sh` richtet das nicht ein. Ohne `calls.conf` läuft der Server normal, nur Anrufe sind aus.

1. coturn installieren, `turnserver.conf` nach `/etc/turnserver.conf`, darin `{{IP}}`, `{{IP6}}` und `{{GEHEIMNIS}}` ersetzen.
   Das Geheimnis (mindestens 32 Zeichen) steht auch in `/etc/kumpelfunk/turn.secret`.
2. `turn-cert.sh` und den Timer einrichten, die übernehmen das Zertifikat von Caddy.
3. In der Firewall 3478 (UDP und TCP) und 5349 (TCP) öffnen. Der Bereich 49160–49559 bleibt zu.
4. `calls.conf` nach `/etc/systemd/system/kumpelfunk.service.d/` und den Server neu starten.

## App

```bash
./gradlew :app:bundleRelease     # app/build/outputs/bundle/release/app-release.aab für den Play Store
./gradlew :app:assembleDebug     # zum Entwickeln, mit änderbarer Serveradresse
```

In `local.properties` stehen `kumpelfunk.firebase` (Pfad zu `google-services.json`) und `kumpelfunk.signing`
(Pfad zu `signing.properties` mit `storeFile`, `storePassword`, `keyAlias`). Beides gehört nie ins Git.

## Tests

```bash
./gradlew :core:test :server:test :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest && tools/device-test.sh <Seriennummer>
```

## Grenzen

- Handy verloren heißt Chats verloren, außer du hast vorher in der App eine Sicherungsdatei erstellt und kennst ihren Code.
- Der Server sieht, wer wem wann schreibt, aber nicht den Inhalt. Er löscht das nach der Zustellung.
- Anrufe laufen immer über den Vermittler. Er kennt während des Gesprächs beide IP-Adressen und die Datenmenge, aber nicht den Inhalt.
- Google sieht, dass und wann ein Handy geweckt wird, aber weder Absender noch Text.
- Nicht abgeholte Nachrichten, Bilder, Videos und Sprachnachrichten verfallen nach 30 Tagen.
- Selbstlöschende Nachrichten verhindern keine Screenshots und wirken erst ab Version 1.2 auf beiden Seiten.
- Wer sicher sein will, wirklich mit der richtigen Person zu schreiben, muss den QR-Code prüfen.

Lizenz: AGPL-3.0, siehe `LICENSE`.
