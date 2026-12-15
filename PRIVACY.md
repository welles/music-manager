# Datenschutzerklärung der App „Music Manager“

Stand: 15. Dezember 2026

Diese Erklärung gilt für die Android-App „Music Manager“ (Paket `dev.welles.musicmanager`), wie sie über Google Play
und als APK verteilt wird.

## Kurz gesagt

Music Manager ist der Player für einen selbst betriebenen Music-Manager-Server. Die App spricht nur mit dem Server,
dessen Adresse du selbst in der App einträgst. Der Entwickler betreibt keinen eigenen Server für die App, erhält keine
Daten von dir und nutzt keine Analyse-, Werbe- oder Tracking-Dienste.

## Was die App an deinen Server sendet

Damit die App funktioniert, tauscht sie mit dem von dir eingetragenen Server aus:

- deine Anfragen an die Bibliothek (Alben, Künstler, Playlists, Suche, auch Sprachsuchen aus Android Auto),
- das Abspielen und Herunterladen von Musik und Covern,
- Wiedergabe-Statistiken (wann ein Song gestartet und gehört wurde),
- Favoriten, Meldungen zu Songs und deren Notizen,
- in der Verwaltung die Änderungen, die du dort vornimmst.

Die Verbindung läuft verschlüsselt über HTTPS (Debug-Builds erlauben für die Entwicklung auch HTTP zu `localhost`).
Was der Server mit diesen Daten macht, bestimmt dessen Betreiber, in der Regel du selbst.

## Was auf deinem Gerät gespeichert wird

- die Serveradresse, der App-API-Schlüssel und gegebenenfalls die Zugangsdaten eines Cloudflare-Access-Diensttokens,
- deine Einstellungen, die aktuelle Warteschlange und noch nicht gesendete Statistiken,
- offline gespeicherte Songs und Cover sowie ein Zwischenspeicher für Cover.

Diese Daten verlassen das Gerät nur in Richtung deines Servers. Sie werden gelöscht, wenn du die App deinstallierst
oder ihre Daten in den Android-Einstellungen löschst. Die App nimmt nicht an der Android-Datensicherung teil.

## Berechtigungen

Die App nutzt den Internetzugang (für deinen Server), den Netzwerkstatus (WLAN oder mobile Daten, für die Wahl der
Streaming-Qualität) und einen Vordergrunddienst zur Medienwiedergabe (damit die Musik im Hintergrund und in Android
Auto weiterläuft). Die APK-Variante, die sich vom Server selbst aktualisiert, darf außerdem Updates installieren; die
Version aus Google Play hat diese Berechtigung nicht.

## Weitergabe an Dritte

Die App gibt keine Daten an Dritte weiter. Google Play selbst kann beim Herunterladen und Aktualisieren der App Daten
nach den Bestimmungen von Google erheben; darauf hat die App keinen Einfluss.

## Kontakt

Fragen zum Datenschutz: nico@welles.email
