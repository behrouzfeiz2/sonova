package app.unstream.android.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.unstream.android.core.Source
import app.unstream.android.core.Track
import java.io.File

/**
 * Track to MediaItem mapping.
 *
 * Local tracks point straight at their file. Direct stream URLs pass
 * through. Everything else becomes an unstream:// URI carrying the track id
 * and the yt-dlp input, which the service data source resolves to a real
 * stream URL at load time. That keeps resolution working for auto-advance,
 * notification skips, and Bluetooth controls, not just UI presses.
 *
 * Only the fields needed to rebuild the queue ride in metadata extras.
 * Local file paths never go into session metadata: other controllers can
 * read it, and a 1000 track queue of full extras risks binder limits.
 * The local URI is recovered from the media item URI itself.
 */

private const val KEY_ID = "unstream.id"
private const val KEY_TITLE = "unstream.title"
private const val KEY_ARTISTS = "unstream.artists"
private const val KEY_ALBUM = "unstream.album"
private const val KEY_ALBUM_ARTIST = "unstream.albumArtist"
private const val KEY_DURATION_SEC = "unstream.durationSec"
private const val KEY_ARTWORK_URL = "unstream.artworkUrl"
private const val KEY_SOURCE = "unstream.source"
private const val KEY_SOURCE_URL = "unstream.sourceUrl"

internal fun Track.playbackUri(resolvedUrl: String? = null): Uri {
    if (!resolvedUrl.isNullOrBlank()) return Uri.parse(resolvedUrl)
    localUri?.takeIf { it.isNotBlank() }?.let { return Uri.parse(it) }
    localPath?.takeIf { it.isNotBlank() }?.let { return Uri.fromFile(File(it)) }
    // Radio streams are arbitrary direct HTTP(S) URLs (often without a file
    // extension), so they bypass yt-dlp resolution entirely.
    if (source == Source.RADIO && sourceUrl?.startsWith("http") == true) {
        return Uri.parse(sourceUrl)
    }
    if (StreamResolver.isDirectPlayable(sourceUrl)) return Uri.parse(sourceUrl)
    val input = StreamResolver.inputFor(this) ?: ""
    // A warmed or earlier resolved URL goes straight in: ExoPlayer needs
    // the real URL suffix to pick HlsMediaSource for .m3u8 streams.
    if (input.isNotBlank()) {
        StreamResolver.cachedUrl(id, input)?.let { return Uri.parse(it) }
    }
    return Uri.Builder()
        .scheme(StreamResolver.SCHEME)
        .authority("stream")
        .appendPath(id)
        .appendQueryParameter("u", input)
        // Catalog identity rides along so stream matching can score
        // candidates and reject remixes, same as downloads.
        .appendQueryParameter("t", title)
        .appendQueryParameter("ar", artists.joinToString("\n"))
        .appendQueryParameter("d", (durationSec ?: -1).toString())
        .appendQueryParameter("p", previewUrl ?: "")
        .build()
}

internal fun Track.toMediaItem(resolvedUrl: String? = null): MediaItem {
    // Defensive copy: provider metadata with blank ids, titles or a
    // non-http artwork URL must never reach the media session.
    val safe = copy(
        id = id.ifBlank { "track-${title.hashCode()}" },
        title = title.ifBlank { "Unknown" },
        artists = artists.filter { it.isNotBlank() }.ifEmpty { listOf("") },
        artworkUrl = artworkUrl?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        },
        sourceUrl = sourceUrl?.takeIf { it.isNotBlank() },
    )
    return safe.toMediaItemInternal(resolvedUrl)
}

private fun Track.toMediaItemInternal(resolvedUrl: String?): MediaItem {
    val extras = Bundle().apply {
        putString(KEY_ID, id)
        putString(KEY_TITLE, title)
        putStringArrayList(KEY_ARTISTS, ArrayList(artists))
        putString(KEY_ALBUM, album)
        putString(KEY_ALBUM_ARTIST, albumArtistLine)
        putInt(KEY_DURATION_SEC, durationSec ?: -1)
        putString(KEY_ARTWORK_URL, artworkUrl)
        putString(KEY_SOURCE, source.name)
        putString(KEY_SOURCE_URL, sourceUrl)
    }
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artistLine.takeIf { it.isNotBlank() })
        .setAlbumTitle(album)
        .setArtworkUri(artworkUrl?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(extras)
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(playbackUri(resolvedUrl))
        .setMediaMetadata(metadata)
        .build()
}

internal fun MediaItem.toTrackOrNull(): Track? {
    val extras = mediaMetadata.extras
    if (extras != null && extras.containsKey(KEY_ID)) {
        return Track(
            id = extras.getString(KEY_ID) ?: mediaId,
            title = extras.getString(KEY_TITLE) ?: mediaMetadata.title?.toString() ?: "",
            artists = extras.getStringArrayList(KEY_ARTISTS)?.toList()
                ?: listOfNotNull(mediaMetadata.artist?.toString()),
            album = extras.getString(KEY_ALBUM),
            albumArtist = extras.getString(KEY_ALBUM_ARTIST),
            durationSec = extras.getInt(KEY_DURATION_SEC, -1).takeIf { it > 0 },
            artworkUrl = extras.getString(KEY_ARTWORK_URL),
            source = runCatching {
                Source.valueOf(extras.getString(KEY_SOURCE) ?: Source.LOCAL.name)
            }.getOrDefault(Source.LOCAL),
            sourceUrl = extras.getString(KEY_SOURCE_URL),
            localUri = localConfiguration?.uri?.toString()
                ?.takeIf { it.startsWith("content://") || it.startsWith("file://") },
        )
    }
    if (mediaId.isBlank() && mediaMetadata.title == null) return null
    return Track(
        id = mediaId,
        title = mediaMetadata.title?.toString() ?: "",
        artists = listOfNotNull(mediaMetadata.artist?.toString()),
        album = mediaMetadata.albumTitle?.toString(),
        artworkUrl = mediaMetadata.artworkUri?.toString(),
        source = Source.LOCAL,
    )
}
