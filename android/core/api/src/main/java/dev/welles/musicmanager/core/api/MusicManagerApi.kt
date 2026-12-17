package dev.welles.musicmanager.core.api

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** A call that failed: no connection ([status] null), or an error answer of the server. */
class ApiException(message: String, val status: Int? = null, cause: Throwable? = null) : IOException(message, cause)

/**
 * Adds what every request to Music Manager needs: the app key, the Cloudflare Access service token and the client's
 * name. Shared by the API, the player's streams and the covers, so they all get through the same way.
 */
class AuthInterceptor(private val config: () -> ServerConfig?, private val clientName: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val c = config() ?: return chain.proceed(chain.request())
        val base = c.baseUrl
        val request = chain.request()
        // Only to our own server. The client follows no redirects (see [configure]), so the keys never go elsewhere.
        val url = request.url
        if (base == null || url.host != base.host || url.port != base.port || url.scheme != base.scheme) return chain.proceed(request)
        val builder = request.newBuilder()
            .header("Authorization", "Bearer ${c.apiKey}")
            .header(CLIENT_HEADER, clientName)
        if (c.accessClientId.isNotBlank()) {
            builder.header("CF-Access-Client-Id", c.accessClientId)
            builder.header("CF-Access-Client-Secret", c.accessClientSecret)
        }
        return chain.proceed(builder.build())
    }

    companion object {
        const val CLIENT_HEADER = "X-Client-Name"

        /**
         * Adds the interceptor to [builder] and turns off redirects: OkHttp would carry the Cloudflare headers to
         * another host, and Cloudflare's redirect to its login page is better answered as "token missing".
         */
        fun configure(builder: OkHttpClient.Builder, config: () -> ServerConfig?, clientName: String): OkHttpClient.Builder =
            builder.addInterceptor(AuthInterceptor(config, clientName)).followRedirects(false).followSslRedirects(false)
    }
}

/** The Music Manager app API (`/api/v1`). */
class MusicManagerApi(private val client: OkHttpClient, private val config: () -> ServerConfig?) {
    // Defaults are sent too (a new source is enabled by default; the server reads a missing value as false); nulls are not.
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val jsonType = "application/json".toMediaType()

    private fun base(): HttpUrl =
        config()?.baseUrl ?: throw ApiException("Kein Server eingerichtet")

    /** URL of an API path, e.g. `songs/tr-1/stream`. */
    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl {
        val builder = base().newBuilder().addPathSegments("api/v1").addPathSegments(path)
        for ((name, value) in query) if (value != null) builder.addQueryParameter(name, value.toString())
        return builder.build()
    }

    /** Stream URL of a song; [maxBitRate] (kbit/s) and [format] ask the server to transcode. */
    fun streamUrl(songId: String, format: String? = null, maxBitRate: Int? = null): HttpUrl =
        url("songs/$songId/stream", "format" to format, "maxBitRate" to maxBitRate)

    fun coverUrl(coverId: String, size: Int? = null): HttpUrl = url("covers/$coverId", "size" to size)

    /** The cover URL for an image view; null without a cover or while no server is set up. */
    fun coverUrlOrNull(coverId: String?, size: Int? = null): String? =
        coverId?.let { runCatching { coverUrl(it, size).toString() }.getOrNull() }

    fun apkUrl(): HttpUrl = url("app/apk")

    /**
     * Signed URL a Cast device streams the song from by itself ([CastLinks]), under [castBase] (the server's
     * `castUrl`) or the app's own address.
     */
    fun castStreamUrl(songId: String, castBase: HttpUrl?, expires: Long): HttpUrl =
        CastLinks.streamUrl(castBase ?: base(), appKey(), songId, expires)

    fun castCoverUrl(coverId: String, size: Int, castBase: HttpUrl?, expires: Long): HttpUrl =
        CastLinks.coverUrl(castBase ?: base(), appKey(), coverId, size, expires)

    private fun appKey(): String = config()?.apiKey?.takeIf { it.isNotBlank() } ?: throw ApiException("Kein Server eingerichtet")

    suspend fun info(): ServerInfo = get("info")

    /**
     * How long the server takes to answer a small request (ms), giving up after [timeoutMs]: for the connection display
     * in the car, where a dead zone must show quickly, not after the usual timeouts.
     */
    suspend fun ping(timeoutMs: Long): Long {
        val start = System.nanoTime()
        send(Request.Builder().url(url("info")).build(), timeoutMs)
        return (System.nanoTime() - start) / 1_000_000
    }
    suspend fun artists(): List<Artist> = get("artists")
    suspend fun artist(id: String): Artist = get("artists/$id")
    suspend fun albums(sort: AlbumSort, offset: Int = 0, limit: Int = 100): List<Album> =
        get("albums", "sort" to sort.value, "offset" to offset, "limit" to limit)
    suspend fun album(id: String): Album = get("albums/$id")
    suspend fun song(id: String): Song = get("songs/$id")
    suspend fun search(query: String, limit: Int = 50): SearchResult = get("search", "q" to query, "limit" to limit)
    /** [timeoutMs]: give up after this long altogether (the car's list must not wait out a dead zone). */
    suspend fun playlists(timeoutMs: Long? = null): List<Playlist> =
        decode(send(Request.Builder().url(url("playlists")).build(), timeoutMs))
    suspend fun playlist(id: String): Playlist = get("playlists/$id")

    /** What the web app's overview shows: files per stage, queue, library, the latest files. */
    suspend fun overview(): Overview = get("overview")

    /** Listening statistics of the last [days] days (7, 30, 365), or of all time when null. */
    suspend fun statistics(days: Int?): Statistics = get("statistics", "days" to days)

    /** All files, newest first, of these [statuses] (all when empty), whose inbox or target path contains [query]. */
    suspend fun files(statuses: Set<String>, query: String?): FilesPage =
        get("files", "status" to statuses.takeIf { it.isNotEmpty() }?.joinToString(","), "q" to query?.takeIf { it.isNotBlank() })

    /**
     * The server's settings as one JSON object: the app changes the fields it knows and sends the whole object back,
     * so fields of a newer server stay as they are.
     */
    suspend fun settings(): kotlinx.serialization.json.JsonObject = get("settings")

    /** Saves the settings; the answer is what the server saved. Out-of-range values are refused with the reason. */
    suspend fun saveSettings(settings: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject =
        decode(send(Request.Builder().url(url("settings")).put(json.encodeToString(settings).toRequestBody(jsonType)).build()))

    suspend fun settingsKeys(): SettingsKeys = get("settings/keys")

    /** The edit form for these library songs, read from their files. */
    suspend fun editForm(songIds: List<String>, entryIds: List<Int> = emptyList()): EditForm = get(
        "library/edit",
        "songIds" to songIds.takeIf { it.isNotEmpty() }?.joinToString(","),
        "entryIds" to entryIds.takeIf { it.isNotEmpty() }?.joinToString(","),
    )

    /** The library's files of a [problem] (all when null) whose path or tags contain [query], with the problem counts. */
    suspend fun libraryTracks(problem: String?, query: String?): LibraryTracks =
        get("library/tracks", "problem" to problem, "q" to query?.takeIf { it.isNotBlank() })

    /**
     * Starts the preview of an edit (with the own rules); [album] etc. null: stays per file. Busy with another job:
     * an [ApiException] with status 409.
     */
    suspend fun previewEdit(rows: List<EditRow>, album: String?, albumArtists: String?, date: String?, genres: String?) {
        val body = EditBody(rows.map { EditRowBody(it.entryId, it.track, it.title, it.artists) }, album, albumArtists, date, genres)
        send(Request.Builder().url(url("library/edit")).post(body(body)).build())
    }

    /** Starts the preview of retagging these songs with the current rules. */
    suspend fun previewRetag(songIds: List<String>, discardOutsideEdits: Boolean = false) {
        send(Request.Builder().url(url("library/retag")).post(body(RetagBody(songIds = songIds, discardOutsideEdits = discardOutsideEdits))).build())
    }

    /** Starts the preview of all library files of [problem] that match [query], as the library page lists them (without its cap). */
    suspend fun previewRetagProblem(problem: String, query: String?) {
        send(Request.Builder().url(url("library/retag")).post(body(RetagBody(discardOutsideEdits = false, problem = problem, q = query))).build())
    }

    /** Builds the preview of these library files again, e.g. discarding their outside edits. */
    suspend fun previewRetagFiles(entryIds: List<Int>, discardOutsideEdits: Boolean) {
        send(Request.Builder().url(url("library/retag")).post(body(RetagBody(entryIds = entryIds, discardOutsideEdits = discardOutsideEdits))).build())
    }

    suspend fun retagState(): RetagState = get("library/retag")

    /** Writes the chosen changes of the preview; with [movePaths] files whose path changes are moved. */
    suspend fun applyRetag(entryIds: List<Int>, movePaths: Boolean, generation: Int) {
        send(Request.Builder().url(url("library/retag/apply")).post(body(RetagApplyBody(entryIds, movePaths, generation))).build())
    }

    suspend fun libraryDuplicates(): LibraryDuplicates = get("library/duplicates")

    /** Starts checking the whole library for duplicates (in the background). */
    suspend fun scanLibraryDuplicates() {
        send(Request.Builder().url(url("library/duplicates/scan")).post(EMPTY).build())
    }

    /** Keeps one file of a group; the others go to the trash. */
    suspend fun keepLibraryDuplicate(key: String, entryId: Int) {
        send(Request.Builder().url(url("library/duplicates/keep")).post(body(LibraryDuplicateKeepBody(key, entryId))).build(), longReadMs = LONG_MS)
    }

    /** Marks a group as no duplicate; it is not shown again. */
    suspend fun dismissLibraryDuplicate(key: String) {
        send(Request.Builder().url(url("library/duplicates/dismiss")).post(body(LibraryDuplicateKeyBody(key))).build())
    }

    suspend fun maintenance(): Maintenance = get("maintenance")

    /** Starts a maintenance job: "covers", "squares" or "replaygain" (busy: an [ApiException] with 409). */
    suspend fun startMaintenance(job: String) {
        send(Request.Builder().url(url("maintenance/$job")).post(EMPTY).build())
    }

    suspend fun spotify(): SpotifyOverview = get("spotify")

    /** Only the connected Spotify account (cheap), for pages with Spotify buttons. */
    suspend fun spotifyAccount(): SpotifyAccountState = get("spotify/account")

    /** The Spotify account's playlists to add; Spotify answers slowly for many, so this waits longer. */
    suspend fun spotifyAvailable(): List<SpotifyAvailable> =
        decode(send(Request.Builder().url(url("spotify/available")).build(), longReadMs = LONG_MS))

    /** Adds a Spotify playlist; the server fetches its tracks before it answers. */
    suspend fun addSpotifyPlaylist(spotifyId: String): SpotifyPlaylist =
        decode(send(Request.Builder().url(url("spotify/playlists")).post(body(SpotifyAddBody(spotifyId))).build(), longReadMs = LONG_MS))

    suspend fun spotifyPlaylist(id: Int): SpotifyPlaylistDetail = get("spotify/playlists/$id")

    /** Removes a playlist; a sync that runs is waited for first. */
    suspend fun removeSpotifyPlaylist(id: Int) {
        send(Request.Builder().url(url("spotify/playlists/$id")).delete().build(), longReadMs = LONG_MS)
    }

    suspend fun syncSpotify() {
        send(Request.Builder().url(url("spotify/sync")).post(EMPTY).build())
    }

    suspend fun setSpotifyMissing(enabled: Boolean) {
        send(Request.Builder().url(url("spotify/missing")).put(body(SpotifyMissingBody(enabled))).build())
    }

    suspend fun disconnectSpotify() {
        send(Request.Builder().url(url("spotify/disconnect")).post(EMPTY).build())
    }

    /** The web page that logs in to Spotify (it needs Spotify's redirect back to the server), for the browser. */
    fun spotifyConnectUrl(): String? = runCatching { base().newBuilder().addPathSegments("spotify/connect").build().toString() }.getOrNull()

    /** The cover of a Spotify playlist, through the web app. */
    fun spotifyCoverUrl(id: Int, version: String?): String? = runCatching {
        base().newBuilder().addPathSegments("api/playlists/spotify/$id/cover").addQueryParameter("size", "300")
            .apply { version?.let { addQueryParameter("v", it) } }.build().toString()
    }.getOrNull()

    suspend fun rules(): Rules = get("rules")

    /** Saves a new ([ArtistRule.id] null) or changed rule; the answer has its ID. */
    suspend fun saveArtistRule(rule: ArtistRule): ArtistRule =
        decode(send(Request.Builder().url(url("rules/artist")).post(body(rule)).build()))

    suspend fun deleteArtistRule(id: Int) {
        send(Request.Builder().url(url("rules/artist/$id")).delete().build())
    }

    /** Saves the artist separators as a whole; the answer is the list as saved. */
    suspend fun saveSplitters(splitters: List<String>): List<String> =
        decode(send(Request.Builder().url(url("rules/splitters")).put(body(SplittersBody(splitters))).build()))

    suspend fun saveSource(source: SourceProfile): SourceProfile =
        decode(send(Request.Builder().url(url("rules/sources")).post(body(source)).build()))

    suspend fun deleteSource(id: Int) {
        send(Request.Builder().url(url("rules/sources/$id")).delete().build())
    }

    /** What the rules make of [artist] and [title]; nothing is saved. */
    suspend fun testRules(artist: String, title: String): RuleTest =
        decode(send(Request.Builder().url(url("rules/test")).post(body(RuleTestBody(artist, title))).build()))

    /** The trash; its sizes are counted on the server, which takes a moment for a big one. */
    suspend fun trash(): Trash = decode(send(Request.Builder().url(url("trash")).build(), longReadMs = LONG_MS))

    /** Deletes everything in the trash for good. */
    suspend fun emptyTrash(): TrashDeleted =
        decode(send(Request.Builder().url(url("trash/empty")).post(EMPTY).build(), longReadMs = LONG_MS))

    /** Deletes one day (first-level folder) of the trash for good. */
    suspend fun deleteTrashFolder(name: String): TrashDeleted =
        decode(send(Request.Builder().url(url("trash/folder/delete")).post(body(TrashFolderBody(name))).build(), longReadMs = LONG_MS))

    /** "Eingang scannen", or with [now] "Sofort verarbeiten" (all waiting groups without their quiet period). */
    suspend fun scanInbox(now: Boolean): ScanResult =
        // The server answers when the scan is done, which can wait for a scan already running.
        decode(send(Request.Builder().url(url("inbox/scan", "now" to now)).post(EMPTY).build(), longReadMs = LONG_MS))

    /** The open reports and the last done ones. */
    suspend fun reports(): List<ReportItem> = get("reports")

    /** Changes a report: a note ("" removes it) and/or done or open again. */
    suspend fun updateReport(id: Int, note: String? = null, resolved: Boolean? = null) {
        send(Request.Builder().url(url("reports/$id")).patch(body(ReportChange(note, resolved))).build())
    }

    /** Adds the reported song to the liked songs on Spotify; the server looks it up there first. */
    suspend fun likeOnSpotify(reportId: Int): SpotifyLike =
        decode(send(Request.Builder().url(url("reports/$reportId/spotify-like")).post(EMPTY).build(), longReadMs = LONG_MS))

    /** Deletes a report altogether (not just the last time it was reported). */
    suspend fun deleteReport(id: Int) {
        send(Request.Builder().url(url("reports/$id/all")).delete().build())
    }

    /** Moves songs of the library to the trash. */
    suspend fun trashSongs(songIds: List<String>): TrashResult =
        decode(send(Request.Builder().url(url("library/trash")).post(body(TrashBody(songIds))).build()))

    suspend fun reviewQueue(): ReviewQueue = get("review")

    suspend fun file(id: Int): FileDetail = get("files/$id")

    /** The tags a MusicBrainz candidate ([candidateKey]) or an external match ([matchKey]) would give; nothing is saved. */
    suspend fun previewChoice(fileId: Int, candidateKey: String? = null, matchKey: String? = null): Tags? =
        decode(send(Request.Builder().url(url("files/$fileId/preview")).post(body(ChoiceBody(candidateKey, matchKey))).build()))

    /** Files the file with this candidate or match. */
    suspend fun choose(fileId: Int, candidateKey: String? = null, matchKey: String? = null) =
        postNoContent("files/$fileId/choose", ChoiceBody(candidateKey, matchKey))

    /** A filed song gets the tags, cover and path of another candidate or match. */
    suspend fun rebook(fileId: Int, candidateKey: String? = null, matchKey: String? = null) =
        postNoContent("files/$fileId/rebook", ChoiceBody(candidateKey, matchKey))

    /** Files the file with the tags it has now ("Vorschau bestätigen"). */
    suspend fun approve(fileId: Int) = postNoContent("files/$fileId/approve", null)

    suspend fun retry(fileId: Int) = postNoContent("files/$fileId/retry", null)

    /** Moves the file to the trash without filing it. */
    suspend fun discard(fileId: Int) = postNoContent("files/$fileId/discard", null)

    /** Tags the files with their best Spotify/Deezer/YouTube match; runs on the server. */
    suspend fun applyExternal(fileIds: List<Int>): BatchStarted =
        decode(send(Request.Builder().url(url("review/external")).post(body(FileIdsBody(fileIds))).build()))

    /** Files every file without a MusicBrainz candidate that has a 100 % match at [source] (deezer, spotify); runs on the server. */
    suspend fun applyPerfect(source: String): BatchStarted =
        decode(send(Request.Builder().url(url("review/perfect")).post(body(SourceBody(source))).build()))

    /** Files every queued file whose best MusicBrainz candidate has at least [minScore] points and the AI's yes. */
    suspend fun applyScored(minScore: Double): BatchStarted =
        decode(send(Request.Builder().url(url("review/scored")).post(body(ScoredBody(minScore))).build()))

    suspend fun searchReleases(query: String): List<ReleaseHit> = get("releases/search", "q" to query)

    /** Free search in "spotify" or "deezer" for a file (also a track link), the hits rated against it; nothing is saved. */
    suspend fun searchExternal(fileId: Int, source: String, query: String): List<ExternalMatch> =
        get("files/$fileId/external/search", "source" to source, "q" to query)

    /** Adds a hit of [searchExternal] (its key is "source:id") to the file's matches, to preview, choose or rebook it there. */
    suspend fun addExternalMatch(fileId: Int, source: String, id: String): ExternalMatch =
        decode(send(Request.Builder().url(url("files/$fileId/external")).post(body(AddMatchBody(source, id))).build()))

    /** Files the files with a release found by search; runs on the server. */
    suspend fun assignRelease(fileIds: List<Int>, releaseId: String): BatchStarted =
        decode(send(Request.Builder().url(url("review/release")).post(body(AssignReleaseBody(fileIds, releaseId))).build()))

    /** A cover of a file of the pipeline ("original" or "result"), through the web app (behind the same access). */
    fun fileCoverUrl(fileId: Int, which: String): String? =
        runCatching { base().newBuilder().addPathSegments("api/files/$fileId/cover").addQueryParameter("which", which).build().toString() }.getOrNull()

    /** The audio of a new file (in the inbox, or its original in the trash), through the web app. */
    fun fileAudioUrl(fileId: Int): String? =
        runCatching { base().newBuilder().addPathSegments("api/audio/file/$fileId").build().toString() }.getOrNull()

    suspend fun duplicates(): Duplicates = get("duplicates")

    /** [decision]: keepNew (replacing the library file [libraryEntryId]), keepExisting or keepBoth. */
    suspend fun resolveDuplicate(fileId: Int, decision: String, libraryEntryId: Int? = null) {
        send(Request.Builder().url(url("duplicates/$fileId/resolve")).post(body(DuplicateDecisionBody(decision, libraryEntryId))).build())
    }

    /** Discards the new files whose audio is the same as in the library, only encoded differently. */
    suspend fun discardSameAudio(fileIds: List<Int>): BatchResult =
        decode(send(Request.Builder().url(url("duplicates/discard-same")).post(body(FileIdsBody(fileIds))).build()))

    /** Discards the new files whose audio is at least [percent] % the same as a library file. */
    suspend fun discardSimilar(fileIds: List<Int>, percent: Int): BatchResult =
        decode(send(Request.Builder().url(url("duplicates/discard-similar")).post(body(DiscardSimilarBody(fileIds, percent))).build()))

    /** The manual tagging form for these files, prefilled; files no longer open are left out. */
    suspend fun manualForm(fileIds: List<Int>): ManualForm = get("review/manual", "ids" to fileIds.joinToString(","))

    /** Where each file of the form would be filed; nothing is saved. */
    suspend fun manualPreview(form: ManualForm): List<String> =
        decode(send(Request.Builder().url(url("review/manual/preview")).post(body(form.body(null))).build()))

    /**
     * Tags the files of the form by hand and files them; [cover] is an image file's bytes. The server looks up genres
     * and translations file by file before it answers, so this waits longer than other requests.
     */
    suspend fun manualTag(form: ManualForm, cover: ByteArray?) {
        val encoded = cover?.let { java.util.Base64.getEncoder().encodeToString(it) }
        send(Request.Builder().url(url("review/manual")).post(body(form.body(encoded))).build(), longReadMs = LONG_MS)
    }

    private fun ManualForm.body(cover: String?) = ManualTagsBody(rows, album, albumArtist, date, genres, cover)

    /** The audio of a library file (by its entry), through the web app. */
    fun libraryAudioUrl(entryId: Int): String? =
        runCatching { base().newBuilder().addPathSegments("api/audio/library/$entryId").build().toString() }.getOrNull()

    /** The cover of a library file (by its entry), through the web app. */
    fun libraryCoverUrl(entryId: Int): String? =
        runCatching { base().newBuilder().addPathSegments("api/library/$entryId/cover").addQueryParameter("size", "300").build().toString() }.getOrNull()

    private suspend fun postNoContent(path: String, value: ChoiceBody?) {
        val request = Request.Builder().url(url(path)).post(value?.let { body(it) } ?: EMPTY).build()
        send(request)
    }

    suspend fun setFavorite(id: String, starred: Boolean) {
        send(Request.Builder().url(url("favorites/$id")).apply { if (starred) put(EMPTY) else delete() }.build())
    }

    suspend fun report(songId: String, note: String? = null): Report =
        decode(send(Request.Builder().url(url("songs/$songId/report")).post(body(ReportBody(note?.takeIf { it.isNotBlank() }))).build()))

    suspend fun withdrawReport(reportId: Int) {
        send(Request.Builder().url(url("reports/$reportId")).delete().build())
    }

    /** A start or a play of a song; [at] is when it happened (ms since 1970), now if null. */
    suspend fun play(songId: String, event: PlayEvent, at: Long? = null) {
        send(Request.Builder().url(url("plays")).post(body(PlayBody(songId, event.value, at))).build())
    }

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, Any?>): T =
        decode(send(Request.Builder().url(url(path, *query)).build()))

    private inline fun <reified T> decode(text: String): T = try {
        json.decodeFromString(text)
    } catch (e: SerializationException) {
        throw ApiException("Unerwartete Antwort des Servers", cause = e)
    } catch (e: IllegalArgumentException) {
        throw ApiException("Unerwartete Antwort des Servers", cause = e)
    }

    private inline fun <reified T> body(value: T): RequestBody = json.encodeToString(value).toRequestBody(jsonType)

    private suspend fun send(request: Request, timeoutMs: Long? = null, longReadMs: Long? = null): String = withContext(Dispatchers.IO) {
        val (code, text) = try {
            val call = (longReadMs?.let { client.newBuilder().readTimeout(it, java.util.concurrent.TimeUnit.MILLISECONDS).build() } ?: client)
                .newCall(request)
            timeoutMs?.let { call.timeout().timeout(it, java.util.concurrent.TimeUnit.MILLISECONDS) }
            call.execute().use { it.code to it.body.string() }
        } catch (e: IOException) {
            // Also a connection that breaks while the answer is read.
            throw ApiException("Server nicht erreichbar: ${e.message}", cause = e)
        }
        if (code !in 200..299) {
            val message = runCatching { json.decodeFromString<ErrorBody>(text).error }.getOrNull()
            throw ApiException(message ?: errorText(code), code)
        }
        text
    }

    private fun errorText(code: Int) = when (code) {
        401 -> "API-Schlüssel ungültig"
        // Cloudflare Access answers with its login page (redirect or 403) when the service token is missing.
        302, 403 -> "Zugriff verweigert (Cloudflare-Access-Token prüfen)"
        404 -> "Nicht gefunden"
        else -> "Serverfehler ($code)"
    }

    private companion object {
        val EMPTY = ByteArray(0).toRequestBody(null)

        /** For requests the server works on a while before it answers. */
        const val LONG_MS = 5 * 60_000L
    }
}
