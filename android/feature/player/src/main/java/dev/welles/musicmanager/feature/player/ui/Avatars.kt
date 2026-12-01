package dev.welles.musicmanager.feature.player.ui

import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.AvatarArtist

/** The pictures of a song's artists, for the artist line. */
internal fun avatars(song: Song, api: MusicManagerApi) = song.artists.map { AvatarArtist(api.coverUrlOrNull(it.id, 96), it.name) }
