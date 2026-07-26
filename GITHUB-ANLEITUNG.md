# Wie du an die fertige App kommst

Du brauchst weder Android Studio noch sonst etwas auf dem Mac. GitHub baut die
App auf seinen eigenen Rechnern, sobald hier etwas hochgeladen wird, und legt
die fertige Datei zum Herunterladen bereit. Für öffentliche Projekte kostenlos.

## Der Bau läuft von allein

Nach jedem Hochladen startet der Bau automatisch. Im Reiter **Actions** siehst
du den Fortschritt. Beim ersten Mal dauert es etwa fünf bis zehn Minuten,
danach weniger, weil GitHub die heruntergeladenen Bausteine zwischenspeichert.

- **Grüner Haken**: fertig, die App liegt bereit.
- **Rotes Kreuz**: auf den Eintrag klicken, den Schritt „APK bauen" aufklappen
  und mir die Fehlermeldung schicken.

Du kannst den Bau auch von Hand anstoßen: **Actions** → links **APK bauen** →
rechts **Run workflow**.

## Auf das Handy holen

Rechts auf der Projektseite unter **Releases** liegt der Eintrag
**Tonbrücke – aktueller Build** mit der Datei `tonbruecke.apk`.

Am einfachsten öffnest du die Projektseite direkt im Browser des Android-Geräts
und lädst die Datei dort herunter. Beim Antippen fragt Android einmal, ob es
Apps aus dieser Quelle installieren darf – bestätigen, fertig.

Bei jeder Änderung wird der Release automatisch durch die neue Version ersetzt.
Auf dem Handy einfach die neue Datei installieren, sie überschreibt die alte.

## Was die App beim ersten Start fragt

- **Mikrofon**: muss erlaubt werden, sonst geht nichts.
- **Benachrichtigungen**: nötig, damit die Aufnahme im Hintergrund weiterläuft.
- **Bluetooth in der Nähe**: nur damit die Namen gekoppelter Geräte in der
  Liste auftauchen.

## Etwas ändern lassen

Schick mir einfach, was anders sein soll. Ich ändere den Code hier im Projekt,
der nächste Bau läuft automatisch, und du lädst die neue Datei aus dem Release
herunter.
