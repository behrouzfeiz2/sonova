package app.unstream.android.core

import androidx.compose.runtime.Immutable

enum class Source { SPOTIFY, DEEZER, APPLE, SOUNDCLOUD, YOUTUBE, LOCAL, RADIO }

@Immutable
data class Track(
    val id: String,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationSec: Int? = null,
    val artworkUrl: String? = null,
    val source: Source,
    val sourceUrl: String? = null,
    val releaseDate: String? = null,
    val trackNumber: Int? = null,
    val previewUrl: String? = null,
    val localUri: String? = null,
    val localPath: String? = null,
    val addedAt: Long = 0L,
    val albumArtist: String? = null,
) {
    val artistLine: String get() = artists.joinToString(", ")
    /** Album-level artist tag, falling back to the lead track artist when absent. */
    val albumArtistLine: String
        get() = albumArtist?.takeIf { it.isNotBlank() }
            ?: artists.firstOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    /** Display join: Persian comma in Persian mode, Latin comma otherwise.
     *  artistLine stays the data join for tags and search queries. */
    fun artistLineFor(persian: Boolean): String =
        artists.filter { it.isNotBlank() }
            .joinToString(if (persian) "\u060C " else ", ")
    val query: String get() = (artists.joinToString(" ") + " " + title).trim()
    val isLocal: Boolean get() = localUri != null
    val isRadio: Boolean get() = source == Source.RADIO
}

@Immutable
data class CollectionInfo(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val source: Source,
    val sourceUrl: String? = null,
    val tracks: List<Track> = emptyList(),
    val kind: Kind = Kind.ALBUM,
    /** Artist discography, loaded with the artist page. */
    val albums: List<CollectionInfo> = emptyList(),
    val playlists: List<CollectionInfo> = emptyList(),
    /** Artist disambiguation signals, when the provider reports them. */
    val followers: Long? = null,
    val albumCount: Int? = null,
    val trackCount: Int? = null,
    val verified: Boolean = false,
    val relatedArtists: List<CollectionInfo> = emptyList(),
) { enum class Kind { ALBUM, PLAYLIST, ARTIST } }

/** Curated official playlists for the Explore section. Tracks are loaded
 *  when a card is opened, so these only carry card metadata. */
@Immutable
data class ExplorePlaylists(
    val spotifyOfficial: List<CollectionInfo> = emptyList(),
    val spotifyCharts: List<CollectionInfo> = emptyList(),
    val deezerTop: List<CollectionInfo> = emptyList(),
) {
    val isEmpty: Boolean
        get() = spotifyOfficial.isEmpty() && spotifyCharts.isEmpty() && deezerTop.isEmpty()
}

@Immutable
data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<CollectionInfo> = emptyList(),
    val artists: List<CollectionInfo> = emptyList(),
    val playlists: List<CollectionInfo> = emptyList(),
    /** Providers that failed or timed out while others answered. Empty
     *  means the result set is complete. */
    val failedSources: List<Source> = emptyList(),
    /** Exact per-provider failure text for the partial banner and the
     *  error screen. Empty when every provider answered. */
    val providerErrors: Map<Source, String> = emptyMap(),
    /** True while slower providers are still running and this is an
     *  early partial result set. */
    val isPartial: Boolean = false,
)

/** Songs and artists that can seed a Spotify-style radio station. */
@Immutable
data class RadioSearchResults(
    val artists: List<CollectionInfo> = emptyList(),
    val tracks: List<Track> = emptyList(),
)

enum class Quality(val kbps: Int?, val label: String) {
    K128(128, "128"), K192(192, "192"), K320(320, "320"), ORIGINAL(null, "Original")
}

enum class DownloadState { QUEUED, SEARCHING, DOWNLOADING, CONVERTING, TAGGING, PAUSED, DONE, FAILED, CANCELLED }

@Immutable
data class DownloadJob(
    val id: String,
    val track: Track,
    val quality: Quality,
    val state: DownloadState = DownloadState.QUEUED,
    val progress: Float = 0f,
    val etaSec: Long? = null,
    val error: String? = null,
    val outputUri: String? = null,
)

@Immutable
data class Lyrics(
    val plain: String? = null,
    val synced: List<LrcLine> = emptyList(),
)

@Immutable
data class LrcLine(val timeMs: Long, val text: String)

fun formatDuration(sec: Int?): String {
    if (sec == null || sec <= 0) return "--:--"
    val m = sec / 60; val s = sec % 60
    return "%d:%02d".format(m, s)
}

fun formatMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
