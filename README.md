# Tonbrücke

Android-App: Ton aufnehmen und **gleichzeitig** live auf einen externen Lautsprecher ausgeben.
Ein- und Ausgabegerät sind frei wählbar, USB-Audio-Interfaces und Bluetooth-Lautsprecher eingeschlossen.

## Was die App kann

- **Eingang wählen**: internes Mikrofon, Klinken-Headset, USB-Audio-Interface (USB-C oder OTG), Bluetooth-Headset-Mikrofon
- **Ausgang wählen**: Bluetooth-Lautsprecher (A2DP), Telefonlautsprecher, Kopfhörer, USB
- **Gleichzeitig aufnehmen und ausgeben** – dieselbe Signalquelle geht parallel in die Datei und auf den Lautsprecher
- Aufnahme als **unkomprimiertes WAV**, 16 Bit, so hoch aufgelöst wie der Eingang es zulässt (48 kHz Stereo, sonst abwärts)
- Segmentierte Pegelanzeige, Eingangsverstärkung, Wiedergabelautstärke
- Läuft im Hintergrund weiter (Vordergrund-Dienst mit Benachrichtigung)
- Aufnahmen abspielen, teilen, löschen

## Bauen

1. Ordner in **Android Studio** öffnen (Ladybug oder neuer).
2. Android Studio fragt nach dem Gradle-Wrapper und legt ihn an – bestätigen.
3. Gerät per USB anschließen, **Run**.

Getestete Konfiguration: AGP 8.6.1, Kotlin 2.0.20, compileSdk 35, minSdk 26 (Android 8.0).

Für eine installierbare Datei ohne Android Studio:
`./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`

## Technische Entscheidungen, die du kennen solltest

**Bluetooth hat Verzögerung.** A2DP puffert, deshalb liegen zwischen Mikrofon und
Lautsprecher etwa 150–250 ms. Das ist eine Eigenschaft des Übertragungsprofils,
keine Einstellungssache – die App zeigt den Hinweis an, sobald du einen
Bluetooth-Ausgang wählst. Für Live-Beschallung ohne hörbaren Versatz braucht es
Kabel oder ein Funksystem. Für Mitschnitt plus Kontrollhören ist die Verzögerung
unproblematisch.

**Die Datei hat Vorrang vor der Wiedergabe.** Die Live-Ausgabe schreibt mit
`WRITE_NON_BLOCKING` in den `AudioTrack`. Wenn die Bluetooth-Strecke stockt,
werden Monitor-Samples verworfen, statt den Lesevorgang vom Mikrofon zu
blockieren. Die Aufnahmedatei bleibt dadurch immer lückenlos. Verworfene Blöcke
werden in der Oberfläche mitgezählt.

**Gerätezuweisung** läuft über `AudioRecord.setPreferredDevice()` und
`AudioTrack.setPreferredDevice()`. Android liefert die Liste über
`AudioManager.getDevices()`; ein `AudioDeviceCallback` aktualisiert die Auswahl
live, wenn du ein USB-Interface ansteckst oder ein Lautsprecher sich verbindet.

**Bluetooth-Mikrofone** laufen nicht über A2DP, sondern über SCO (Telefonqualität,
oft 16 kHz mono). Die App schaltet SCO automatisch ein, wenn du einen solchen
Eingang wählst, und danach wieder aus.

**USB-Aufnahmegeräte** funktionieren, sobald Android sie als Klasse-konformes
Audiointerface erkennt. Interfaces mit eigenem Treiberzwang erscheinen nicht in
der Liste. Ein USB-C-Hub mit Stromversorgung hilft bei Interfaces, die mehr
Strom ziehen, als das Telefon liefert.

**Abtastrate und Kanäle** werden beim Öffnen ausgehandelt: zuerst 48 kHz Stereo,
dann abwärts bis 16 kHz mono. Als Quelle wird `UNPROCESSED` bevorzugt, damit
Android keine Sprachbearbeitung über das Signal legt; fällt das Gerät darauf
zurück, greift `MIC`.

## Speicherort

`Android/data/de.tonbruecke.app/files/Music/` auf dem Gerät.
Über den Teilen-Knopf lässt sich jede Aufnahme direkt weiterschicken.
