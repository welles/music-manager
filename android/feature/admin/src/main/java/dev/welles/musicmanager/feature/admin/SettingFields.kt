package dev.welles.musicmanager.feature.admin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** An outside service whose key the server needs for a setting. */
enum class Needs { Anthropic, LastFm, Spotify }

/** One field of the settings page, at a path in the settings' JSON (e.g. `weights.match`). */
sealed class SettingField(val path: String, val label: String, val help: String? = null, val needs: Needs? = null) {
    class Switch(path: String, label: String, help: String? = null, needs: Needs? = null) : SettingField(path, label, help, needs)

    /** A whole number in [min]..[max]. */
    class Whole(path: String, label: String, val min: Int, val max: Int = Int.MAX_VALUE, help: String? = null) : SettingField(path, label, help)

    /** A decimal number in [min]..[max]; a comma counts as the decimal point. */
    class Decimal(path: String, label: String, val min: Double = Double.NEGATIVE_INFINITY, val max: Double = Double.POSITIVE_INFINITY, help: String? = null) :
        SettingField(path, label, help)

    class Line(path: String, label: String, help: String? = null) : SettingField(path, label, help)

    /** A list of short values, typed comma separated. */
    class Items(path: String, label: String, help: String? = null) : SettingField(path, label, help)

    /** A list of lines (e.g. "Drum And Bass = Drum & Bass"), one per line. */
    class Lines(path: String, label: String, help: String? = null) : SettingField(path, label, help)

    /** One of [options] (value to label). */
    class Choice(path: String, label: String, val options: List<Pair<String, String>>, help: String? = null) : SettingField(path, label, help)
}

class SettingSection(val title: String, val fields: List<SettingField>)

private val models = listOf(
    "claude-haiku-5-5" to "Claude Haiku 5.5 – am günstigsten",
    "claude-sonnet-5-5" to "Claude Sonnet 5.5 – Mittelklasse",
    "claude-opus-5-5" to "Claude Opus 5.5 – am stärksten",
)

/**
 * The sections of the web page "Einstellungen", in its order and words; not here: its maintenance actions and the
 * weight maps per release status and type (kept as they are). Like the web page, only the switches that cannot work
 * without a key are greyed out; the others only have the server's hint there.
 */
val settingSections = listOf(
    SettingSection(
        "Eingang und Automatik",
        listOf(
            SettingField.Switch("inboxWatchEnabled", "Eingang automatisch überwachen"),
            SettingField.Switch("autoFileConfidentMatches", "Sichere Treffer automatisch einsortieren"),
            SettingField.Whole("inboxQuietSeconds", "Ruhezeit (s)", min = 0),
            SettingField.Whole("inboxScanIntervalSeconds", "Scan-Intervall (s)", min = 2),
            SettingField.Items("audioExtensions", "Audio-Dateiendungen"),
            SettingField.Items("additionalFilePatterns", "Zusätzlich mitverschieben"),
            SettingField.Whole("trashRetentionDays", "Papierkorb aufbewahren (Tage)", min = 0, help = "0 = nie automatisch löschen"),
        ),
    ),
    SettingSection(
        "Erkennung und Release-Auswahl",
        listOf(
            SettingField.Decimal("acoustIdMinScore", "AcoustID-Mindestscore (0–1)", 0.0, 1.0),
            SettingField.Whole("textSearchMinScore", "Textsuche-Mindestscore (0–100)", 0, 100),
            SettingField.Whole("maxRecordingsPerFile", "Max. Recordings je Datei", min = 1),
            SettingField.Decimal("lengthToleranceSeconds", "Längentoleranz (s)", min = 0.0),
            SettingField.Decimal("scoreMarginThreshold", "Mindestabstand zum Zweiten (Punkte)", min = 0.0),
            SettingField.Decimal("minCandidateConfidence", "Mindest-Bewertung (0–1)", 0.0, 1.0),
            SettingField.Items("preferredCountries", "Bevorzugte Länder (Reihenfolge)"),
            SettingField.Items("preferredFormats", "Bevorzugte Formate"),
        ),
    ),
    SettingSection(
        "Gewichtung der Heuristik",
        listOf(
            "match" to "Erkennung", "titleSimilarity" to "Titel", "artistSimilarity" to "Künstler", "albumSimilarity" to "Album",
            "albumArtistSimilarity" to "Album-Künstler", "trackNumber" to "Tracknummer", "groupSameRelease" to "Ordner: gleiches Release",
            "groupSameReleaseGroup" to "Ordner: gleiche Gruppe", "lengthMatch" to "Länge passt", "lengthMismatchPerSecond" to "Längenabweichung je s",
            "lengthMismatchMax" to "Längenabweichung max.", "dateTag" to "Datum-Tag", "earliestRelease" to "Frühester Release",
            "earliestReleaseYears" to "Datum: Jahre bis 0", "country" to "Land", "format" to "Format",
        ).map { (key, label) -> SettingField.Decimal("weights.$key", label) },
    ),
    SettingSection(
        "Metadaten",
        listOf(
            SettingField.Switch("standardizeArtists", "Künstlernamen standardisieren"),
            SettingField.Switch("convertPunctuation", "Typografische Satzzeichen umwandeln"),
            SettingField.Line("artistLocale", "Künstlernamen übersetzen (Locale)", help = "z. B. en; leer = aus"),
            SettingField.Switch("artistImagesEnabled", "Künstlerbilder laden (Wikidata, Deezer, Spotify)"),
            SettingField.Switch("writeMarkersToFiles", "Song-ID, Hinzugefügt-Datum, Favorit und Bewertung in die Dateien schreiben"),
            SettingField.Whole("reportUnstarSeconds", "Melden per Favorit (s)", 0, 120, help = "Favorit + wieder entfernt = Meldung; 0 = aus"),
            SettingField.Switch("playlistFiles", "Playlists als M3U8-Dateien im Ordner „Playlists“ führen"),
            SettingField.Switch("writeCoverJpg", "Cover groß (bis 1200 px) als cover.jpg in den Albumordner schreiben"),
            SettingField.Whole("coverSize", "Cover-Größe in der Datei (px)", min = 100),
            SettingField.Whole("aacBitrateKbps", "AAC-Bitrate (kbps)", 64, 512),
            SettingField.Switch("writeReplayGain", "Lautstärke neuer Lieder messen (ReplayGain-Tags)"),
        ),
    ),
    SettingSection(
        "Genres",
        listOf(
            SettingField.Switch("useGenres", "Genres schreiben"),
            SettingField.Switch("useLastFmGenres", "Last.fm als Ersatz", needs = Needs.LastFm),
            SettingField.Switch("useArtistGenres", "Künstler-Genres als Ersatz"),
            SettingField.Switch("keepOriginalGenres", "Vorhandene Genres behalten"),
            SettingField.Switch("aiGenreCheck", "KI prüft Künstler-Genres", needs = Needs.Anthropic),
            SettingField.Switch("useAudioGenres", "Audioanalyse als Ersatz", help = "Genres aus dem Ton, wenn keine Quelle welche hat"),
            SettingField.Switch("aiGenreSuggestions", "Testballon: KI schlägt Genres vor, wenn nichts gefunden wird", needs = Needs.Anthropic),
            SettingField.Whole("maxGenres", "Max. Genres", min = 0),
            SettingField.Whole("minGenreUsagePercent", "Mindestanteil %", 0, 100, help = "vom stärksten Genre"),
            SettingField.Items("genreFilter", "Genres ausfiltern"),
            SettingField.Lines(
                "genreMap", "Eigene Schreibweisen",
                help = "Eine Zeile pro Genre: „Drum And Bass = Drum & Bass“; rechts leer lassen, um ein Genre zu streichen",
            ),
        ),
    ),
    SettingSection(
        "Fremdquellen (Titel ohne MusicBrainz)",
        listOf(
            SettingField.Switch("spotifyEnabled", "Spotify durchsuchen"),
            SettingField.Switch("deezerEnabled", "Deezer durchsuchen"),
            SettingField.Decimal("externalMinScore", "Mindest-Übereinstimmung (0–1)", 0.0, 1.0),
        ),
    ),
    SettingSection(
        "KI (Claude)",
        listOf(
            SettingField.Switch("aiDecisionEnabled", "Unsichere Fälle zuerst an die KI"),
            SettingField.Switch("aiSuggestForUnknown", "Vorschläge für Titel ohne MusicBrainz"),
            SettingField.Switch("translateForeignTitles", "Nicht-lateinische Titel übersetzen: „English (Original)“"),
            SettingField.Choice(
                "aiCleanupMode", "Tag-Bereinigung per KI",
                listOf("off" to "Aus", "whenMessy" to "Nur bei chaotischen Tags", "always" to "Immer"),
            ),
            SettingField.Decimal("aiMinConfidence", "Mindest-Sicherheit KI (0–1)", 0.0, 1.0),
            SettingField.Choice("aiModel", "Modell für Release-Entscheidungen", models, help = "Wenige Aufrufe, braucht Urteilsvermögen"),
            SettingField.Choice("aiSimpleModel", "Modell für Bereinigung, Vorschläge, Übersetzung", models, help = "Die meisten Aufrufe, einfache Aufgaben"),
            SettingField.Choice("aiEffort", "Denkaufwand", listOf("low" to "niedrig", "medium" to "mittel", "high" to "hoch")),
        ),
    ),
)

/**
 * What changed from [saved] to [edited]: the changed values only, objects field by field (so the server merges them
 * into what it has now). Numbers count as equal by value: 30 and 30.0 are the same setting.
 */
fun changes(saved: JsonObject, edited: JsonObject): JsonObject {
    val result = mutableMapOf<String, JsonElement>()
    for ((key, value) in edited) {
        val before = saved[key]
        if (value is JsonObject && before is JsonObject) {
            changes(before, value).takeIf { it.isNotEmpty() }?.let { result[key] = it }
        } else if (!same(before, value)) {
            result[key] = value
        }
    }
    return JsonObject(result)
}

private fun same(a: JsonElement?, b: JsonElement?): Boolean {
    if (a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString) {
        val x = a.doubleOrNull
        val y = b.doubleOrNull
        if (x != null && y != null) return x == y
    }
    return a == b
}

/** The value at a dotted [path], or null. */
fun JsonObject.at(path: String): JsonElement? =
    path.split('.').fold(this as JsonElement?) { node, key -> (node as? JsonObject)?.get(key) }

/** A copy with [value] at the dotted [path]; objects on the way are kept with their other fields. */
fun JsonObject.with(path: String, value: JsonElement): JsonObject {
    val keys = path.split('.')
    val head = keys.first()
    if (keys.size == 1) return JsonObject(this + (head to value))
    val inner = this[head] as? JsonObject ?: JsonObject(emptyMap())
    return JsonObject(this + (head to inner.with(keys.drop(1).joinToString("."), value)))
}

/** How a field's value is shown in its text box. */
fun SettingField.text(settings: JsonObject): String {
    val value = settings.at(path)
    return when (this) {
        is SettingField.Items -> (value as? JsonArray)?.joinToString(", ") { it.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty()
        is SettingField.Lines -> (value as? JsonArray)?.joinToString("\n") { it.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty()
        is SettingField.Decimal -> (value as? JsonPrimitive)?.doubleOrNull?.let { formatDecimal(it) }.orEmpty()
        else -> (value as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
}

/** A decimal without a needless ".0", with a comma as on the web page. */
fun formatDecimal(value: Double): String =
    if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString() else value.toString().replace('.', ',')

/**
 * The JSON for what was typed into a text field, or the reason it is not valid. A switch or choice is set directly,
 * not through this.
 */
fun SettingField.parse(text: String): Result<JsonElement> = when (this) {
    is SettingField.Whole -> text.trim().toIntOrNull()
        ?.let { if (it in min..max) Result.success(JsonPrimitive(it)) else Result.failure(IllegalArgumentException(range(min, max))) }
        ?: Result.failure(IllegalArgumentException("Eine ganze Zahl"))
    is SettingField.Decimal -> text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        ?.let { if (it in min..max) Result.success(JsonPrimitive(it)) else Result.failure(IllegalArgumentException(range(min, max))) }
        ?: Result.failure(IllegalArgumentException("Eine Zahl"))
    is SettingField.Items -> Result.success(JsonArray(text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::JsonPrimitive)))
    is SettingField.Lines -> Result.success(JsonArray(text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.map(::JsonPrimitive)))
    else -> Result.success(JsonPrimitive(text.trim()))
}

private fun <T : Comparable<T>> range(min: T, max: T): String = when {
    max is Int && max == Int.MAX_VALUE || max is Double && max.isInfinite() -> "Mindestens ${show(min)}"
    min is Double && min.isInfinite() -> "Höchstens ${show(max)}"
    else -> "Zwischen ${show(min)} und ${show(max)}"
}

private fun show(value: Any): String = if (value is Double) formatDecimal(value) else value.toString()

/** Whether a switch is on. */
fun SettingField.Switch.isOn(settings: JsonObject): Boolean = (settings.at(path) as? JsonPrimitive)?.booleanOrNull == true

/** The chosen value of a choice. */
fun SettingField.Choice.value(settings: JsonObject): String? = (settings.at(path) as? JsonPrimitive)?.contentOrNull

/** For a whole-number field: its value (used by tests). */
fun SettingField.Whole.value(settings: JsonObject): Int? = (settings.at(path) as? JsonPrimitive)?.intOrNull
