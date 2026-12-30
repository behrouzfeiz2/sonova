package app.unstream.android.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.unstream.android.core.LibraryRepository
import app.unstream.android.core.LibraryScanState
import app.unstream.android.core.Lyrics
import app.unstream.android.core.Playlist
import app.unstream.android.core.Source
import app.unstream.android.core.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------
// Room schema. Library rows hold downloaded metadata plus lyrics so the
// player and karaoke view work offline. Playlist rows store a metadata
// snapshot per entry, because a playlist can hold tracks that are not
// downloaded yet (SPEC 9.3).
// ---------------------------------------------------------------------------

@Entity(tableName = "library_tracks")
data class LibraryTrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artists: String, // joined with unit separator
    val album: String?,
    val albumArtist: String?,
    val durationSec: Int?,
    val artworkUrl: String?,
    val source: String,
    val sourceUrl: String?,
    val releaseDate: String?,
    val trackNumber: Int?,
    val localUri: String?,
    val localPath: String?,
    val fileName: String?,
    val sizeBytes: Long = 0,
    val addedAt: Long = 0,
    val lyricsPlain: String? = null,
    val lyricsSynced: String? = null, // LRC text
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index("playlistId")],
)
data class PlaylistTrackEntity(
    val playlistId: Long,
    val trackId: String,
    val position: Int,
    val title: String,
    val artists: String,
    val album: String?,
    val albumArtist: String?,
    val durationSec: Int?,
    val artworkUrl: String?,
    val source: String,
    val sourceUrl: String?,
    val releaseDate: String?,
    val trackNumber: Int?,
    val addedAt: Long,
)

/**
 * Observed library row without lyrics text. Lyrics can be kilobytes per
 * track, so they stay out of the query that re-emits on every library
 * change and are observed separately below.
 */
data class LibraryTrackRow(
    val id: String,
    val title: String,
    val artists: String,
    val album: String?,
    val albumArtist: String?,
    val durationSec: Int?,
    val artworkUrl: String?,
    val source: String,
    val sourceUrl: String?,
    val releaseDate: String?,
    val trackNumber: Int?,
    val localUri: String?,
    val localPath: String?,
    val addedAt: Long,
)

data class LibraryLyricsRow(
    val id: String,
    val lyricsPlain: String?,
    val lyricsSynced: String?,
)

@Dao
interface LibraryDao {
    @Query(
        "SELECT id, title, artists, album, albumArtist, durationSec, artworkUrl, source, " +
            "sourceUrl, releaseDate, trackNumber, localUri, localPath, addedAt " +
            "FROM library_tracks ORDER BY addedAt DESC",
    )
    fun observeTracks(): Flow<List<LibraryTrackRow>>

    @Query("SELECT * FROM library_tracks")
    suspend fun allTracks(): List<LibraryTrackEntity>

    @Query("SELECT * FROM library_tracks WHERE id = :id")
    suspend fun trackById(id: String): LibraryTrackEntity?

    @Query(
        "SELECT id, lyricsPlain, lyricsSynced FROM library_tracks WHERE id = :id",
    )
    suspend fun lyricsById(id: String): LibraryLyricsRow?

    @Query("DELETE FROM library_tracks WHERE id = :id AND localUri = :uri")
    suspend fun deleteTrackIfUri(id: String, uri: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(track: LibraryTrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<LibraryTrackEntity>)

    @Query("DELETE FROM library_tracks WHERE id IN (:ids)")
    suspend fun deleteTracks(ids: List<String>)

    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position")
    fun observePlaylistTracks(): Flow<List<PlaylistTrackEntity>>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position")
    suspend fun playlistTracks(playlistId: Long): List<PlaylistTrackEntity>

    @Insert
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String, now: Long)

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touchPlaylist(id: Long, now: Long)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deletePlaylistTracks(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistTrack(track: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun deletePlaylistTrack(playlistId: Long, trackId: String)

    @Query(
        "UPDATE playlist_tracks SET position = :position " +
            "WHERE playlistId = :playlistId AND trackId = :trackId",
    )
    suspend fun setPosition(playlistId: Long, trackId: String, position: Int)
}

@Database(
    entities = [LibraryTrackEntity::class, PlaylistEntity::class, PlaylistTrackEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class UnstreamDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}

private const val ARTIST_SEP = "\u001F"

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE library_tracks ADD COLUMN albumArtist TEXT")
        db.execSQL("ALTER TABLE playlist_tracks ADD COLUMN albumArtist TEXT")
        // Existing rows get the lead artist as their best available album-artist value.
        db.execSQL(
            "UPDATE library_tracks SET albumArtist = CASE " +
                "WHEN instr(artists, char(31)) > 0 " +
                "THEN substr(artists, 1, instr(artists, char(31)) - 1) " +
                "ELSE artists END",
        )
        db.execSQL(
            "UPDATE playlist_tracks SET albumArtist = CASE " +
                "WHEN instr(artists, char(31)) > 0 " +
                "THEN substr(artists, 1, instr(artists, char(31)) - 1) " +
                "ELSE artists END",
        )
    }
}

private fun Track.toEntity(
    localUri: String?,
    localPath: String?,
    fileName: String?,
    lyrics: Lyrics? = null,
    addedAt: Long = System.currentTimeMillis(),
): LibraryTrackEntity = LibraryTrackEntity(
    id = id,
    title = title,
    artists = artists.joinToString(ARTIST_SEP),
    album = album,
    albumArtist = albumArtistLine.takeIf { it.isNotBlank() },
    durationSec = durationSec,
    artworkUrl = artworkUrl,
    source = source.name,
    sourceUrl = sourceUrl,
    releaseDate = releaseDate,
    trackNumber = trackNumber,
    localUri = localUri,
    localPath = localPath,
    fileName = fileName,
    addedAt = addedAt,
    lyricsPlain = lyrics?.plain,
    lyricsSynced = lyrics?.synced?.takeIf { it.isNotEmpty() }?.let { lrcToText(it) },
)

/** Stored artist list. Empty sentinel when unknown, UI localizes blank. */
private fun String.toArtistList(): List<String> =
    split(ARTIST_SEP).filter { it.isNotEmpty() }.ifEmpty { listOf("") }

private fun LibraryTrackRow.toTrack(): Track = Track(
    id = id,
    title = title,
    artists = artists.toArtistList(),
    album = album,
    albumArtist = albumArtist,
    durationSec = durationSec,
    artworkUrl = artworkUrl,
    source = runCatching { Source.valueOf(source) }.getOrDefault(Source.LOCAL),
    sourceUrl = sourceUrl,
    releaseDate = releaseDate,
    trackNumber = trackNumber,
    localUri = localUri,
    localPath = localPath,
    addedAt = addedAt,
)

private fun PlaylistTrackEntity.toTrack(): Track = Track(
    id = trackId,
    title = title,
    artists = artists.toArtistList(),
    album = album,
    albumArtist = albumArtist,
    durationSec = durationSec,
    artworkUrl = artworkUrl,
    source = runCatching { Source.valueOf(source) }.getOrDefault(Source.LOCAL),
    sourceUrl = sourceUrl,
    releaseDate = releaseDate,
    trackNumber = trackNumber,
    addedAt = addedAt,
)

/** Precomputed match key: bare title plus lead artist (SPEC 9.4). */
private fun titleArtistKey(title: String, artistLine: String): String =
    bareTitle(title) + "\u001F" + leadArtist(artistLine)

/**
 * Library is every song MediaStore knows on the device (all external
 * volumes, all folders) plus Room metadata. refresh() scans MediaStore
 * and merges: songs already on the phone appear, downloaded tracks keep
 * their catalog metadata and lyrics, rows whose file vanished are pruned.
 * Pruning only ever happens after a complete scan with the audio
 * permission granted: a failed or partial scan changes no row it did not
 * see, so a MediaStore error can never wipe downloaded metadata and
 * lyrics.
 */
class LibraryRepositoryImpl(context: Context) : LibraryRepository {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val db: UnstreamDatabase = Room.databaseBuilder(
        appContext, UnstreamDatabase::class.java, "unstream.db",
    ).addMigrations(MIGRATION_1_2).build()
    // No destructive fallback: a future schema bump without a migration
    // must fail loudly in testing, never wipe playlists on a user phone.
    // Before bumping the version, export the schema (needs the Room
    // schemaLocation KSP arg in Gradle) and write the migration.
    private val dao = db.libraryDao()

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    override val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    override val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    // Starts as scanning because init always kicks off a first scan, so a
    // ViewModel created right after does not queue a second full scan.
    private val _scanState = MutableStateFlow(LibraryScanState(isScanning = true))
    override val scanState: StateFlow<LibraryScanState> = _scanState.asStateFlow()

    /** Merged playlist contents, library copy preferred when downloaded. */
    @Volatile
    private var playlistContents: Map<Long, List<Track>> = emptyMap()

    /** Small LRU of lyrics loaded on demand. Stored lyrics for the whole
     *  library are never held parsed in memory. */
    private val lyricsCache = LinkedHashMap<String, Lyrics>(16, 0.75f, true)

    /** First library track per title plus lead artist key, for lyrics. */
    @Volatile
    private var trackByTitleArtist: Map<String, Track> = emptyMap()

    /**
     * Serializes refresh (including prune), download registration and
     * lyrics storage, so a scan merge can never overwrite a row that a
     * download just registered, or prune it before it is seen.
     */
    private val mutationMutex = Mutex()

    init {
        scope.launch {
            combine(dao.observeTracks(), dao.observePlaylistTracks()) { library, entries ->
                library to entries
            }.collect { (library, entries) ->
                val libraryTracks = library.map { it.toTrack() }
                _tracks.value = libraryTracks
                val index = LibraryIndex(libraryTracks)
                trackByTitleArtist = index.byTitleArtist
                playlistContents = entries.groupBy { it.playlistId }.mapValues { (_, rows) ->
                    rows.sortedBy { it.position }.map { row ->
                        mergeWithLibrary(row.toTrack(), index)
                    }
                }
            }
        }
        scope.launch {
            combine(dao.observePlaylists(), dao.observePlaylistTracks()) { lists, entries ->
                val byPlaylist = entries.groupBy { it.playlistId }
                lists.map { entity ->
                    Playlist(
                        id = entity.id,
                        name = entity.name,
                        trackIds = byPlaylist[entity.id].orEmpty()
                            .sortedBy { it.position }.map { it.trackId },
                        createdAt = entity.createdAt,
                    )
                }
            }.collect { _playlists.value = it }
        }
        scope.launch { runCatching { refresh() } }
    }

    /** Match keys precomputed once per library emission, not per entry. */
    private class LibraryIndex(tracks: List<Track>) {
        val byId: Map<String, Track> = tracks.associateBy { it.id }
        val byTitleArtist: Map<String, Track> = LinkedHashMap<String, Track>().apply {
            for (track in tracks) {
                putIfAbsent(titleArtistKey(track.title, track.artistLine), track)
            }
        }
        val byBareTitle: Map<String, List<Track>> = tracks.groupBy { bareTitle(it.title) }
    }

    /** Match order per SPEC 9.4: id, bare title plus lead artist, then
     *  bare title with duration within 3 seconds. */
    private fun mergeWithLibrary(snapshot: Track, index: LibraryIndex): Track {
        val match = index.byId[snapshot.id]
            ?: index.byTitleArtist[titleArtistKey(snapshot.title, snapshot.artistLine)]
            ?: snapshot.durationSec?.let { wanted ->
                index.byBareTitle[bareTitle(snapshot.title)]?.firstOrNull {
                    it.durationSec != null &&
                        kotlin.math.abs(it.durationSec - wanted) <= 3
                }
            }
        if (match == null) return snapshot
        // Keep the playlist entry id so removal and reorder keep working,
        // take the local file fields from the library copy.
        return snapshot.copy(
            localUri = match.localUri,
            localPath = match.localPath,
            durationSec = snapshot.durationSec ?: match.durationSec,
            artworkUrl = snapshot.artworkUrl ?: match.artworkUrl,
        )
    }

    /** Only what is already in the small cache. Use [loadLyrics] to read
     *  stored lyrics from disk. */
    fun cachedLyrics(track: Track): Lyrics? = synchronized(lyricsCache) {
        lyricsCache[track.id]
            ?: trackByTitleArtist[titleArtistKey(track.title, track.artistLine)]
                ?.let { lyricsCache[it.id] }
    }

    /** Stored lyrics for this track, by id or title plus lead artist. */
    suspend fun loadLyrics(track: Track): Lyrics? {
        cachedLyrics(track)?.let { return it }
        val row = withContext(Dispatchers.IO) {
            dao.lyricsById(track.id)
                ?: trackByTitleArtist[titleArtistKey(track.title, track.artistLine)]
                    ?.let { dao.lyricsById(it.id) }
        } ?: return null
        val synced = row.lyricsSynced?.let { parseLrc(it) }.orEmpty()
        if (row.lyricsPlain == null && synced.isEmpty()) return null
        val lyrics = Lyrics(plain = row.lyricsPlain, synced = synced)
        synchronized(lyricsCache) {
            lyricsCache[row.id] = lyrics
            while (lyricsCache.size > 32) {
                lyricsCache.remove(lyricsCache.keys.first())
            }
        }
        return lyrics
    }

    /** Roll back a download registration, only if the row still points at
     *  the file that attempt saved (a retry may have replaced it). */
    suspend fun removeDownloadIfUri(trackId: String, uri: String) {
        withContext(Dispatchers.IO) {
            mutationMutex.withLock { dao.deleteTrackIfUri(trackId, uri) }
        }
    }

    /** Called by the download manager after a file lands in MediaStore. */
    suspend fun registerDownload(
        track: Track,
        uri: String,
        path: String?,
        fileName: String?,
        lyrics: Lyrics?,
    ) {
        withContext(Dispatchers.IO) {
            mutationMutex.withLock { registerDownloadLocked(track, uri, path, fileName, lyrics) }
        }
    }

    private suspend fun registerDownloadLocked(
        track: Track,
        uri: String,
        path: String?,
        fileName: String?,
        lyrics: Lyrics?,
    ) {
        val existing = dao.trackById(track.id)
        dao.upsertTrack(
            track.toEntity(
                localUri = uri,
                localPath = path,
                fileName = fileName,
                lyrics = lyrics ?: existing?.let {
                    Lyrics(
                        plain = it.lyricsPlain,
                        synced = it.lyricsSynced?.let { text -> parseLrc(text) }.orEmpty(),
                    )
                },
                addedAt = existing?.addedAt?.takeIf { it > 0 }
                    ?: System.currentTimeMillis(),
            ),
        )
    }

    suspend fun storeLyrics(trackId: String, lyrics: Lyrics) {
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                val existing = dao.trackById(trackId) ?: return@withLock
                dao.upsertTrack(
                    existing.copy(
                        lyricsPlain = lyrics.plain,
                        lyricsSynced = lyrics.synced.takeIf { it.isNotEmpty() }
                            ?.let { lrcToText(it) },
                    ),
                )
                synchronized(lyricsCache) { lyricsCache[trackId] = lyrics }
            }
        }
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Ask Android to index public music folders, bounded wait. */
    private fun triggerMediaRescan() {
        runCatching {
            val roots = listOf(
                android.os.Environment.DIRECTORY_MUSIC,
                android.os.Environment.DIRECTORY_DOWNLOADS,
                android.os.Environment.DIRECTORY_DCIM,
            ).mapNotNull {
                android.os.Environment.getExternalStoragePublicDirectory(it)?.absolutePath
            } + listOf("/storage/emulated/0/Music", "/storage/emulated/0/Download")
            val paths = roots.distinct().filter { java.io.File(it).exists() }
            if (paths.isEmpty()) return
            val latch = java.util.concurrent.CountDownLatch(paths.size)
            android.media.MediaScannerConnection.scanFile(
                appContext, paths.toTypedArray(), null,
            ) { _, _ -> latch.countDown() }
            latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
        }.onFailure { Log.w("Library", "Media rescan trigger failed", it) }
    }

    override suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock { refreshLocked() }
    }

    /**
     * Scan, merge and prune under [mutationMutex]. A failed scan returns
     * without touching any row. Prune runs only after a complete scan
     * with audio permission, in the same Room transaction as the upserts,
     * so observers see one emission for the whole refresh.
     */
    private suspend fun refreshLocked(): Boolean {
        _scanState.value = _scanState.value.copy(isScanning = true, foundCount = 0)
        try {
            return refreshLockedInner()
        } finally {
            _scanState.value = _scanState.value.copy(isScanning = false)
        }
    }

    private suspend fun refreshLockedInner(): Boolean {
        var scan = scanMediaStore()
        // Fresh ROM or restored storage: MediaStore may not have indexed
        // existing music yet, so a granted scan can legitimately see
        // zero songs. Ask the media scanner to index the public music
        // folders once, then scan again before giving up empty.
        if (scan is ScanResult.Success && scan.files.isEmpty() && hasAudioPermission()) {
            triggerMediaRescan()
            scan = scanMediaStore()
        }
        if (scan is ScanResult.Failure) {
            Log.w("Library", "MediaStore scan failed, keeping existing library", scan.cause)
            return false
        }
        val success = scan as ScanResult.Success
        val scanned = success.files
        val existing = dao.allTracks()

        // Match keys precomputed once, not normalized again per comparison.
        val byId = existing.associateBy { it.id }
        val byUri = existing.filter { it.localUri != null }.associateBy { it.localUri }
        // Downloads register under the aggregate external uri while a
        // per volume scan reports external_primary for the same file, so
        // the bare MediaStore id on the primary volume is its own key.
        val byPrimaryMediaId = HashMap<Long, LibraryTrackEntity>()
        val byFileName = HashMap<String, MutableList<LibraryTrackEntity>>()
        val byFileNameSize = HashMap<String, MutableList<LibraryTrackEntity>>()
        val byTitleArtist = HashMap<String, MutableList<LibraryTrackEntity>>()
        for (entity in existing) {
            entity.localUri?.let { uri ->
                primaryMediaId(uri)?.let { byPrimaryMediaId.putIfAbsent(it, entity) }
            }
            entity.fileName?.lowercase()?.let { name ->
                byFileName.getOrPut(name) { mutableListOf() }.add(entity)
                if (entity.sizeBytes > 0) {
                    byFileNameSize.getOrPut("$name|${entity.sizeBytes}") { mutableListOf() }
                        .add(entity)
                }
            }
            val key = titleArtistKey(
                entity.title,
                entity.artists.replace(ARTIST_SEP, ", "),
            )
            byTitleArtist.getOrPut(key) { mutableListOf() }.add(entity)
        }

        val matchedIds = HashSet<String>()
        val upserts = LinkedHashMap<String, LibraryTrackEntity>()

        fun takeUnmatched(
            lists: Map<String, MutableList<LibraryTrackEntity>>,
            key: String,
            accept: (LibraryTrackEntity) -> Boolean = { true },
        ): LibraryTrackEntity? {
            val list = lists[key] ?: return null
            val index = list.indexOfFirst { it.id !in matchedIds && accept(it) }
            return if (index < 0) null else list.removeAt(index)
        }

        for (file in scanned) {
            val fileNameKey = file.fileName?.lowercase()
            val titleArtist = titleArtistKey(file.title, file.artistLine)
            // Strong keys first: exact uri, row id, primary MediaStore id,
            // then filename plus exact size. Filename alone and title plus
            // artist are weak: two different local files can share both, so
            // they only merge a file inside Music/Unstream (a download
            // being rediscovered), or when filename and title plus artist
            // agree on the same existing row.
            val entity = byUri[file.localUri]?.takeIf { it.id !in matchedIds }
                ?: byId[file.id]?.takeIf { it.id !in matchedIds }
                ?: file.primaryMediaId?.let { byPrimaryMediaId[it] }
                    ?.takeIf { it.id !in matchedIds }
                ?: fileNameKey?.takeIf { file.sizeBytes > 0 }?.let {
                    takeUnmatched(byFileNameSize, "$it|${file.sizeBytes}")
                }
                ?: if (file.inUnstreamFolder) {
                    fileNameKey?.let { takeUnmatched(byFileName, it) }
                        ?: takeUnmatched(byTitleArtist, titleArtist)
                } else {
                    fileNameKey?.let { name ->
                        takeUnmatched(byFileName, name) { candidate ->
                            titleArtistKey(
                                candidate.title,
                                candidate.artists.replace(ARTIST_SEP, ", "),
                            ) == titleArtist
                        }
                    }
                }
            if (entity != null) {
                matchedIds.add(entity.id)
                val merged = entity.copy(
                    albumArtist = file.track.albumArtist?.takeIf { it.isNotBlank() } ?: entity.albumArtist,
                    localUri = file.localUri,
                    localPath = file.localPath ?: entity.localPath,
                    fileName = file.fileName ?: entity.fileName,
                    durationSec = file.durationSec ?: entity.durationSec,
                    artworkUrl = entity.artworkUrl ?: file.artworkUrl,
                    sizeBytes = file.sizeBytes,
                )
                if (merged != entity) upserts[entity.id] = merged
            } else {
                upserts[file.id] = file.toEntity(
                    localUri = file.localUri,
                    localPath = file.localPath,
                    fileName = file.fileName,
                    addedAt = file.addedAt.takeIf { it > 0 }
                        ?: System.currentTimeMillis(),
                ).copy(sizeBytes = file.sizeBytes)
                matchedIds.add(file.id)
            }
        }

        // Prune only on a complete scan the app was allowed to see in
        // full. Permission is rechecked here, not just at scan time, so a
        // permission limited view keeps every existing row, downloaded
        // metadata included. Rows on a volume this scan did not read
        // (card removed) and metadata rows with no file also stay.
        val stale = if (success.canPrune && hasAudioPermission()) {
            existing.filter { entity ->
                entity.id !in matchedIds &&
                    entity.localUri != null &&
                    uriVolume(entity.localUri)?.let { it in success.scannedVolumes } == true
            }.map { it.id }
        } else {
            emptyList()
        }
        if (upserts.isNotEmpty() || stale.isNotEmpty()) {
            db.withTransaction {
                upserts.values.chunked(500).forEach { dao.upsertTracks(it) }
                stale.chunked(500).forEach { dao.deleteTracks(it) }
            }
        }
        _scanState.value = LibraryScanState(
            isScanning = true,
            foundCount = scanned.size,
            lastScanAtMs = System.currentTimeMillis(),
        )
        return true
    }

    /** MediaStore id when [uri] is on the primary volume, else null. The
     *  aggregate external uri and the external_primary uri name the same
     *  file, removable volume ids can collide with primary ones. */
    private fun primaryMediaId(uri: String): Long? {
        val parts = uri.removePrefix("content://media/").split('/')
        if (parts.size != 4 || parts[1] != "audio" || parts[2] != "media") return null
        if (parts[0] != "external" && parts[0] != "external_primary") return null
        return parts[3].toLongOrNull()
    }

    /** Volume segment of a MediaStore uri, normalized so the aggregate
     *  external uri counts as the primary volume. Null for other uris,
     *  which are then never pruned. */
    private fun uriVolume(uri: String?): String? {
        if (uri == null) return null
        val parts = uri.removePrefix("content://media/").split('/')
        if (parts.size != 4 || parts[1] != "audio" || parts[2] != "media") return null
        return if (parts[0] == "external") "external_primary" else parts[0]
    }

    private data class ScannedFile(
        val track: Track,
        val fileName: String?,
        val sizeBytes: Long,
        /** Inside Music/Unstream, where downloads land. Weak match keys
         *  are trusted there and scan filters never hide the file. */
        val inUnstreamFolder: Boolean,
        val primaryMediaId: Long?,
    ) {
        val id: String get() = track.id
        val title: String get() = track.title
        val artistLine: String get() = track.artistLine
        val durationSec: Int? get() = track.durationSec
        val artworkUrl: String? get() = track.artworkUrl
        val localUri: String? get() = track.localUri
        val localPath: String? get() = track.localPath
        val addedAt: Long get() = track.addedAt
        fun toEntity(
            localUri: String?, localPath: String?, fileName: String?, addedAt: Long,
        ): LibraryTrackEntity =
            track.toEntity(localUri, localPath, fileName, addedAt = addedAt)
    }

    /**
     * A scan either read MediaStore or it did not happen. There is no
     * empty-list-on-error path: Failure leaves every row untouched, and
     * Success only allows pruning when every volume read cleanly, the
     * result was not truncated at the cap, and the audio permission was
     * granted, so a partial or permission limited view never deletes
     * metadata. [Success.scannedVolumes] names the volumes actually
     * read, normalized so the aggregate external uri counts as primary.
     */
    private sealed class ScanResult {
        data class Success(
            val files: List<ScannedFile>,
            val canPrune: Boolean,
            val scannedVolumes: Set<String>,
        ) : ScanResult()
        data class Failure(val cause: Throwable?) : ScanResult()
    }

    /**
     * Whole device scan: every external volume MediaStore reports (API
     * 29 and up, per volume content uri; the aggregate external uri
     * below that), every folder, newest first. Rows are read straight
     * off the cursor in batches, no per row queries and no artwork
     * decode, and progress is published every 200 accepted songs so a
     * slow phone still shows a moving count. A volume that fails to
     * read does not sink the others, it only blocks pruning.
     */
    private fun scanMediaStore(): ScanResult {
        val volumes: List<Pair<String, Uri>> = if (Build.VERSION.SDK_INT >= 29) {
            val names = runCatching { MediaStore.getExternalVolumeNames(appContext) }
                .getOrDefault(emptySet())
            if (names.isEmpty()) {
                listOf(PRIMARY_VOLUME to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            } else {
                // Primary storage first, so the cap can never starve it
                // behind a huge removable card.
                names.sortedBy { if (it == PRIMARY_VOLUME) 0 else 1 }
                    .map { it to MediaStore.Audio.Media.getContentUri(it) }
            }
        } else {
            listOf(PRIMARY_VOLUME to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        }

        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.MediaColumns.DATA,
        )
        if (Build.VERSION.SDK_INT >= 29) {
            projection.add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            projection.add(MediaStore.MediaColumns.ALBUM_ARTIST)
        }
        // Broad in SQL, exact in Kotlin below: any audio mime or a music
        // extension, plus everything in Music/Unstream whatever it claims
        // to be, minus files still being written by their owner app.
        val selection = buildString {
            append('(')
            append(MediaStore.MediaColumns.MIME_TYPE).append(" LIKE 'audio/%'")
            for (ext in MUSIC_EXTENSIONS) {
                append(" OR ").append(MediaStore.MediaColumns.DISPLAY_NAME)
                    .append(" LIKE '%.").append(ext).append('\'')
            }
            if (Build.VERSION.SDK_INT >= 29) {
                append(" OR ").append(MediaStore.MediaColumns.RELATIVE_PATH)
                    .append(" LIKE 'Music/Unstream%'")
            } else {
                append(" OR ").append(MediaStore.MediaColumns.DATA)
                    .append(" LIKE '%/Music/Unstream/%'")
            }
            append(')')
            if (Build.VERSION.SDK_INT >= 29) {
                append(" AND (").append(MediaStore.MediaColumns.IS_PENDING)
                    .append(" = 0 OR ").append(MediaStore.MediaColumns.IS_PENDING)
                    .append(" IS NULL)")
            }
        }

        val out = ArrayList<ScannedFile>()
        val seenUris = HashSet<String>()
        val seenPaths = HashSet<String>()
        val scannedVolumes = LinkedHashSet<String>()
        var volumesFailed = 0
        var lastFailure: Throwable? = null
        var truncated = false

        // Some OEM providers reject the tone flag columns. One retry
        // without them still scans, path and duration filters carry on.
        val fallbackProjection = projection.filterNot {
            it == MediaStore.Audio.Media.IS_RINGTONE ||
                it == MediaStore.Audio.Media.IS_NOTIFICATION ||
                it == MediaStore.Audio.Media.IS_ALARM ||
                it == MediaStore.MediaColumns.ALBUM_ARTIST
        }.toTypedArray()

        for ((volume, collection) in volumes) {
            if (truncated) break
            try {
                val cursor = try {
                    appContext.contentResolver.query(
                        collection, projection.toTypedArray(), selection, null,
                        "${MediaStore.Audio.Media.DATE_ADDED} DESC",
                    )
                } catch (e: IllegalArgumentException) {
                    Log.w("Library", "Scan projection rejected on $volume, retrying", e)
                    appContext.contentResolver.query(
                        collection, fallbackProjection, selection, null,
                        "${MediaStore.Audio.Media.DATE_ADDED} DESC",
                    )
                } ?: throw IllegalStateException("MediaStore returned no cursor for $volume")
                cursor.use { c ->
                    fun col(name: String) = c.getColumnIndex(name)
                    val idCol = col(MediaStore.Audio.Media._ID)
                    val titleCol = col(MediaStore.Audio.Media.TITLE)
                    val artistCol = col(MediaStore.Audio.Media.ARTIST)
                    val albumArtistCol =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            col(MediaStore.MediaColumns.ALBUM_ARTIST)
                        } else {
                            -1
                        }
                    val albumCol = col(MediaStore.Audio.Media.ALBUM)
                    val durationCol = col(MediaStore.Audio.Media.DURATION)
                    val addedCol = col(MediaStore.Audio.Media.DATE_ADDED)
                    val sizeCol = col(MediaStore.Audio.Media.SIZE)
                    val nameCol = col(MediaStore.Audio.Media.DISPLAY_NAME)
                    val albumIdCol = col(MediaStore.Audio.Media.ALBUM_ID)
                    val trackCol = col(MediaStore.Audio.Media.TRACK)
                    val yearCol = col(MediaStore.Audio.Media.YEAR)
                    val mimeCol = col(MediaStore.MediaColumns.MIME_TYPE)
                    val ringtoneCol = col(MediaStore.Audio.Media.IS_RINGTONE)
                    val notificationCol = col(MediaStore.Audio.Media.IS_NOTIFICATION)
                    val alarmCol = col(MediaStore.Audio.Media.IS_ALARM)
                    val dataCol = col(MediaStore.MediaColumns.DATA)
                    val relativeCol = if (Build.VERSION.SDK_INT >= 29) {
                        col(MediaStore.MediaColumns.RELATIVE_PATH)
                    } else {
                        -1
                    }
                    if (idCol < 0) throw IllegalStateException("MediaStore cursor has no id column")
                    fun text(column: Int): String? =
                        if (column >= 0 && !c.isNull(column)) c.getString(column) else null
                    fun long(column: Int): Long =
                        if (column >= 0 && !c.isNull(column)) c.getLong(column) else 0L
                    fun flag(column: Int): Boolean = long(column) != 0L

                    var volumeComplete = true
                    while (c.moveToNext()) {
                        if (out.size >= MAX_SCAN_FILES) {
                            // More candidates exist than the cap allows,
                            // so this scan did not see everything and
                            // must never prune.
                            truncated = true
                            volumeComplete = false
                            break
                        }
                        val mediaId = c.getLong(idCol)
                        val uri = ContentUris.withAppendedId(collection, mediaId)
                        val uriText = uri.toString()
                        if (!seenUris.add(uriText)) continue
                        val fileName = text(nameCol)
                        val dataPath = text(dataCol)
                        // The same file can surface under two volume
                        // uris; one path is one song.
                        if (!dataPath.isNullOrBlank() &&
                            !seenPaths.add(dataPath.lowercase())
                        ) {
                            continue
                        }
                        val durationMs = long(durationCol)
                        val pathKey = pathKey(text(relativeCol), dataPath)
                        val inUnstreamFolder = "/music/unstream/" in pathKey
                        if (!inUnstreamFolder && !isMusicFile(
                                fileName = fileName,
                                mimeType = text(mimeCol),
                                pathKey = pathKey,
                                durationMs = durationMs,
                                isRingtone = flag(ringtoneCol),
                                isNotification = flag(notificationCol),
                                isAlarm = flag(alarmCol),
                            )
                        ) {
                            continue
                        }
                        val rawTitle = text(titleCol)
                        val rawArtist = text(artistCol)
                        // Untagged fallback: split the filename stem on " - ".
                        // Unknown artist or title stays empty, UI localizes it.
                        val stem = fileName?.substringBeforeLast('.').orEmpty()
                        val (artist, title) = when {
                            !rawTitle.isNullOrBlank() ->
                                (rawArtist?.takeIf { it != "<unknown>" }.orEmpty()) to rawTitle
                            stem.contains(" - ") ->
                                stem.substringBefore(" - ") to stem.substringAfter(" - ")
                            stem.isNotEmpty() -> "" to stem
                            else -> "" to ""
                        }
                        val albumId = long(albumIdCol)
                        val trackNumberRaw = long(trackCol).toInt()
                        val year = long(yearCol).toInt()
                        val track = Track(
                            id = uriText,
                            title = title,
                            artists = listOf(artist),
                            album = text(albumCol)?.takeIf { it != "<unknown>" },
                            albumArtist = text(albumArtistCol)?.takeIf {
                                !it.isNullOrBlank() && it != "<unknown>"
                            },
                            durationSec = (durationMs / 1000).toInt().takeIf { it > 0 },
                            artworkUrl = if (albumId > 0) {
                                "content://media/external/audio/albumart/$albumId"
                            } else {
                                null
                            },
                            source = Source.LOCAL,
                            releaseDate = year.takeIf { it > 0 }?.toString(),
                            // MediaStore packs disc and track as disc * 1000 + track.
                            trackNumber = (trackNumberRaw % 1000).takeIf { it > 0 },
                            localUri = uriText,
                            localPath = dataPath,
                            addedAt = long(addedCol) * 1000,
                        )
                        out.add(
                            ScannedFile(
                                track = track,
                                fileName = fileName,
                                sizeBytes = long(sizeCol),
                                inUnstreamFolder = inUnstreamFolder,
                                primaryMediaId = primaryMediaId(uriText),
                            ),
                        )
                        if (out.size % SCAN_PROGRESS_EVERY == 0) {
                            _scanState.value = _scanState.value.copy(
                                isScanning = true, foundCount = out.size,
                            )
                        }
                    }
                    if (volumeComplete) {
                        scannedVolumes.add(
                            if (volume == "external") PRIMARY_VOLUME else volume,
                        )
                    }
                }
            } catch (e: Exception) {
                volumesFailed++
                lastFailure = e
                Log.w("Library", "MediaStore scan failed for volume $volume", e)
            }
            _scanState.value = _scanState.value.copy(
                isScanning = true, foundCount = out.size,
            )
        }

        if (scannedVolumes.isEmpty() && volumesFailed > 0) {
            return ScanResult.Failure(lastFailure)
        }
        return ScanResult.Success(
            files = out,
            canPrune = hasAudioPermission() && volumesFailed == 0 && !truncated,
            scannedVolumes = scannedVolumes,
        )
    }

    /** Lowercase folder path with slashes on both ends, from
     *  RELATIVE_PATH when present, else the DATA path minus its file
     *  name. Folder heuristics match against this. */
    private fun pathKey(relativePath: String?, dataPath: String?): String {
        val folder = relativePath?.takeIf { it.isNotBlank() }
            ?: dataPath?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
            ?: return "/"
        return "/" + folder.lowercase().replace('\\', '/').trim('/') + "/"
    }

    /**
     * Song or noise. Music formats pass by extension or mime, everything
     * else in the audio table (voice notes, call recordings, ringtones,
     * notification and alarm sounds, game clips) stays out. Songs in
     * Download, Telegram and WhatsApp media folders pass like any other
     * folder. Unknown duration (0) is kept, a known duration under 15
     * seconds is a clip, not a song. Files in Music/Unstream never reach
     * this check, downloads are always library songs.
     */
    private fun isMusicFile(
        fileName: String?,
        mimeType: String?,
        pathKey: String,
        durationMs: Long,
        isRingtone: Boolean,
        isNotification: Boolean,
        isAlarm: Boolean,
    ): Boolean {
        if (isRingtone || isNotification || isAlarm) return false
        val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in NON_MUSIC_EXTENSIONS) return false
        val mime = mimeType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        if (ext !in MUSIC_EXTENSIONS && mime !in MUSIC_MIMES) return false
        if (EXCLUDED_PATH_PARTS.any { it in pathKey }) return false
        // WhatsApp push to talk voice messages, wherever they were copied.
        if (fileName?.startsWith("PTT-", ignoreCase = true) == true) return false
        if (durationMs in 1 until MIN_SONG_DURATION_MS) return false
        // Recorder folders hold voice memos unless the file is long
        // enough to plausibly be a song someone recorded or copied there.
        if (VOICE_PATH_PARTS.any { it in pathKey } &&
            durationMs < MIN_RECORDED_SONG_MS
        ) {
            return false
        }
        return true
    }

    override suspend fun createPlaylist(name: String): Long = withContext(Dispatchers.IO) {
        if (name.isBlank()) return@withContext -1L
        mutationMutex.withLock {
            val now = System.currentTimeMillis()
            dao.insertPlaylist(
                PlaylistEntity(
                    name = name.trim().take(200),
                    createdAt = now, updatedAt = now,
                ),
            )
        }
    }

    override suspend fun renamePlaylist(id: Long, name: String) {
        if (name.isBlank()) return
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                dao.renamePlaylist(id, name.trim().take(200),
                    System.currentTimeMillis())
            }
        }
    }

    override suspend fun deletePlaylist(id: Long) {
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                db.withTransaction {
                    dao.deletePlaylistTracks(id)
                    dao.deletePlaylist(id)
                }
            }
        }
    }

    override suspend fun addToPlaylist(playlistId: Long, track: Track): Boolean {
        return withContext(Dispatchers.IO) {
            mutationMutex.withLock {
            val rows = dao.playlistTracks(playlistId)
            val duplicate = rows.any { row ->
                row.trackId == track.id ||
                    (bareTitle(row.title) == bareTitle(track.title) &&
                        leadArtist(row.artists.replace(ARTIST_SEP, ", ")) ==
                        leadArtist(track.artistLine))
            }
            if (duplicate) return@withContext false
            val position = (rows.maxOfOrNull { it.position } ?: -1) + 1
            db.withTransaction {
            dao.upsertPlaylistTrack(
                PlaylistTrackEntity(
                    playlistId = playlistId,
                    trackId = track.id,
                    position = position,
                    title = track.title.take(500),
                    artists = track.artists.take(20).joinToString(ARTIST_SEP),
                    album = track.album,
                    albumArtist = track.albumArtistLine.takeIf { it.isNotBlank() },
                    durationSec = track.durationSec,
                    artworkUrl = track.artworkUrl,
                    source = track.source.name,
                    sourceUrl = track.sourceUrl,
                    releaseDate = track.releaseDate,
                    trackNumber = track.trackNumber,
                    addedAt = System.currentTimeMillis(),
                ),
            )
            if (track.isLocal) {
                // Make sure a local file added from outside a scan persists.
                if (dao.trackById(track.id) == null) {
                    dao.upsertTrack(
                        track.toEntity(
                            localUri = track.localUri,
                            localPath = track.localPath,
                            fileName = track.localPath?.substringAfterLast('/'),
                        ),
                    )
                }
            }
            dao.touchPlaylist(playlistId, System.currentTimeMillis())
            }
            true
            }
        }
    }

    override suspend fun removeFromPlaylist(playlistId: Long, trackId: String) {
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                db.withTransaction {
                    dao.deletePlaylistTrack(playlistId, trackId)
                    // Re-pack positions so reorder math stays simple.
                    dao.playlistTracks(playlistId).forEachIndexed { idx, row ->
                        if (row.position != idx) dao.setPosition(playlistId, row.trackId, idx)
                    }
                    dao.touchPlaylist(playlistId, System.currentTimeMillis())
                }
            }
        }
    }

    override suspend fun reorderPlaylist(playlistId: Long, trackIds: List<String>) {
        return withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                val rows = dao.playlistTracks(playlistId)
                val known = rows.map { it.trackId }.toSet()
                // Ids omitted from the order list keep their place at the end, so
                // a reorder racing an add never drops a song (SPEC 9.3).
                val ordered = trackIds.filter { it in known } +
                    rows.map { it.trackId }.filter { it !in trackIds }
                // One transaction: observers never see duplicate positions
                // halfway through a reorder.
                db.withTransaction {
                    ordered.forEachIndexed { idx, trackId ->
                        dao.setPosition(playlistId, trackId, idx)
                    }
                    dao.touchPlaylist(playlistId, System.currentTimeMillis())
                }
            }
        }
    }

    private companion object {
        const val MAX_SCAN_FILES = 20000
        const val SCAN_PROGRESS_EVERY = 200
        const val PRIMARY_VOLUME = "external_primary"
        /** Known duration below this is a clip or sound effect. */
        const val MIN_SONG_DURATION_MS = 15_000L
        /** Recorder folder files shorter than this read as voice memos. */
        const val MIN_RECORDED_SONG_MS = 60_000L

        val MUSIC_EXTENSIONS = listOf(
            "mp3", "m4a", "flac", "ogg", "opus", "wav", "aac",
        )
        val MUSIC_MIMES = setOf(
            "audio/mpeg", "audio/mp3", "audio/mp4", "audio/x-m4a",
            "audio/mp4a-latm", "audio/flac", "audio/x-flac",
            "audio/ogg", "audio/opus", "audio/x-opus",
            "audio/wav", "audio/x-wav", "audio/vnd.wave", "audio/wave",
            "audio/aac", "audio/x-aac",
        )
        /** Voice and tone formats, out even when the mime claims music. */
        val NON_MUSIC_EXTENSIONS = setOf(
            "amr", "awb", "3gp", "3gpp", "mid", "midi", "xmf", "mxmf",
            "rtttl", "rtx", "ota", "imy",
        )
        /** Folders that hold tones and voice messages, never songs. */
        val EXCLUDED_PATH_PARTS = listOf(
            "/ringtones/", "/ringtone/", "/notifications/", "/notification/",
            "/alarms/", "/alarm/",
            "voice notes", "voicenotes", "voice messages", "voicemessages",
            "/call recordings/", "callrecording", "/recorded calls/",
            "/ptt/",
        )
        /** Recorder folders, kept only for song length files. */
        val VOICE_PATH_PARTS = listOf(
            "/recordings/", "sound recordings", "voice recorder",
            "/recorder/", "/voice/",
        )
    }

    override fun tracksFor(playlist: Playlist): List<Track> {
        // playlistContents and playlists are fed by separate Room
        // collectors, so after a removal the playlist flow can emit
        // the new trackIds before the contents cache catches up.
        // Returning the cache as-is resurrects the removed track in
        // the UI. Always order and filter cached rows by the current
        // trackIds; persistence already deleted the row.
        val cached = playlistContents[playlist.id].orEmpty()
        val ordered = orderByIds(playlist.trackIds, cached) { it.id }
        if (ordered.size == playlist.trackIds.size) return ordered
        val found = ordered.mapTo(HashSet()) { it.id }
        val library = _tracks.value
        return ordered + playlist.trackIds
            .filter { it !in found }
            .mapNotNull { id -> library.firstOrNull { it.id == id } }
    }
}
