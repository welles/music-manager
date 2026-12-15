# Datenschutzerklärung der App „Music Manager“

Stand: 15. Dezember 2026

Diese Erklärung gilt für die Android-App „Music Manager“ (Paket `dev.welles.musicmanager`), wie sie über Google Play
und als APK verteilt wird.

## Verantwortlich

Nico Welles, Entwickler der App. Kontakt: nico@welles.email

## Kurz gesagt

Music Manager ist der Player für einen selbst betriebenen Music-Manager-Server. Deine Daten sendet die App nur an den
Server, dessen Adresse du selbst in der App einträgst (einzige Ausnahme: Vorschaubilder in der
Verwaltung, siehe unten). Der Entwickler betreibt keinen eigenen Server für die App,
erhält keine Daten von dir und nutzt keine Analyse-, Werbe- oder Tracking-Dienste.

## Was die App an deinen Server sendet

Damit die App funktioniert, tauscht sie mit dem von dir eingetragenen Server aus:

- deine Anfragen an die Bibliothek (Alben, Künstler, Playlists, Suche, auch Sprachsuchen aus Android Auto: die
  Spracherkennung übernimmt Android bzw. Google Assistant, die App erhält und sendet nur den erkannten Text),
- das Abspielen und Herunterladen von Musik und Covern,
- Wiedergabe-Statistiken (welcher Song wann gestartet und gehört wurde),
- Favoriten, Meldungen zu Songs und deren Notizen,
- in der Verwaltung die Änderungen, die du dort vornimmst, einschließlich eines Coverbilds, das du dafür auswählst,
- bei jeder Anfrage den Namen des Clients („Music Manager Android“), damit der Server die Wiedergaben zuordnen kann.

Die Verbindung läuft verschlüsselt über HTTPS. Was der Server mit diesen Daten macht und wie lange er sie speichert,
bestimmt dessen Betreiber, in der Regel du selbst.

## Vorschaubilder von anderen Diensten

In der Verwaltung (Prüfung neuer Songs, Release-Suche, Spotify-Playlists) zeigt die App Vorschaubilder, die sie direkt
derzeit bei Cover Art Archive bzw. Internet Archive, Spotify, Deezer oder YouTube abruft; dein Server nennt ihr dafür die
Adressen. Dabei erfahren diese Dienste, wie bei jedem Bildabruf im Internet, deine IP-Adresse und welches Bild
abgerufen wird. Zugangsdaten oder andere Daten aus der App erhalten sie nicht. Tippst du auf einen Spotify-Link,
öffnet die App ihn in deinem Browser bzw. in der Spotify-App.

## Was auf deinem Gerät gespeichert wird

- die Serveradresse, der App-API-Schlüssel und gegebenenfalls die Zugangsdaten eines Cloudflare-Access-Diensttokens,
- deine Einstellungen, die aktuelle Warteschlange mit dem Fortschritt des laufenden Songs und noch nicht gesendete
  Wiedergabe-Statistiken,
- offline gespeicherte Songs und Cover sowie ein Zwischenspeicher für Cover,
- in der APK-Variante zeitweise ein heruntergeladenes App-Update.

Alles liegt im privaten Speicher der App. Titel, Cover und die Bibliothek stellt die App außerdem dem System, Android
Auto und den Mediensteuerungen auf dem Gerät bereit, wie jede Musik-App.

## Speicherdauer und Löschung

Der Entwickler speichert keine Daten von dir. Auf dem Gerät werden noch nicht gesendete Statistiken gelöscht, sobald
der Server sie angenommen oder endgültig abgelehnt hat; offline gespeicherte Songs werden entfernt, wenn du sie löschst oder das eingestellte
Speicherlimit erreicht ist. Alle Daten der App werden gelöscht, wenn du die App deinstallierst oder ihre Daten in den
Android-Einstellungen löschst. Die App ist von der Cloud-Sicherung von Android ausgenommen; bei einer direkten
Übertragung auf ein neues Gerät kann Android die App-Daten aber mitnehmen. Daten auf deinem Server
(Wiedergabe-Verlauf, Favoriten, Meldungen) löscht dessen Betreiber.

## Sicherheit

Die App sendet ihre Zugangsdaten nur an den eingetragenen Server und folgt dabei keinen Weiterleitungen zu anderen
Adressen. Die Verbindung ist mit HTTPS verschlüsselt; unverschlüsseltes HTTP erlauben nur Entwicklungs-Builds, die
nicht verteilt werden.

## Berechtigungen

Die App nutzt den Internetzugang (für deinen Server und die oben genannten Vorschaubilder), den Netzwerkstatus (WLAN oder mobile Daten, für die Wahl der
Streaming-Qualität), das Wachhalten des Geräts während der Wiedergabe und einen Vordergrunddienst zur Medienwiedergabe
(damit die Musik im Hintergrund und in Android Auto weiterläuft). Die APK-Variante, die sich vom Server selbst
aktualisiert, darf außerdem Updates installieren; die Version aus Google Play hat diese Berechtigung nicht.

## Weitergabe an Dritte

Die App gibt keine Daten an Dritte weiter, abgesehen von den Bildabrufen oben. Google Play selbst kann beim
Herunterladen und Aktualisieren der App Daten nach den Bestimmungen von Google erheben; darauf hat die App keinen
Einfluss.

## Kontakt

Fragen zum Datenschutz: nico@welles.email
