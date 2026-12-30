package app.unstream.android.download

import app.unstream.android.core.Lyrics
import app.unstream.android.core.Track
import app.unstream.android.data.HttpClient
import java.io.File
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.ArtworkFactory

/**
 * Tag writing with jaudiotagger (SPEC 7.5). Best effort by design: a cover
 * fetch failure or an untaggable container never fails the download.
 * Raw AAC, WAV and WebM have no tagger in jaudiotagger and are left alone.
 * Downloads therefore prefer m4a/mp3 (yt-dlp `ext=m4a` preference and
 * InnerTube mp4 preference); only ORIGINAL-quality sources that exist solely
 * as WebM/Opus keep their container untagged. Playlists and MediaStore still
 * carry the catalog metadata for those files.
 */
object Tagging {
    private val TAGGABLE = setOf("mp3", "m4a", "mp4", "ogg", "opus", "flac")

    suspend fun tag(file: File, track: Track, lyrics: Lyrics?, http: HttpClient) {
        val ext = file.extension.lowercase()
        if (ext !in TAGGABLE) return
        val coverFile = fetchCover(track.artworkUrl, file.parentFile, http)
        // Tag a copy and only replace the original after the tagged file
        // reads back cleanly, so a tagger failure can never leave a worse
        // file than the download produced.
        val workFile = File(
            file.parentFile,
            file.nameWithoutExtension + ".tagging." + ext,
        )
        try {
            file.copyTo(workFile, overwrite = true)
            val audioFile = AudioFileIO.read(workFile)
            val tag = audioFile.tagOrCreateAndSetDefault
            fun set(key: FieldKey, value: String?) {
                if (value.isNullOrBlank()) return
                try {
                    tag.setField(key, value)
                } catch (e: Exception) {
                    // Some containers reject some fields. Skip that field.
                }
            }
            set(FieldKey.TITLE, track.title)
            set(FieldKey.ARTIST, track.artistLine)
            set(FieldKey.ALBUM_ARTIST, track.albumArtistLine)
            set(FieldKey.ALBUM, track.album)
            track.trackNumber?.takeIf { it > 0 }?.let { set(FieldKey.TRACK, it.toString()) }
            set(FieldKey.YEAR, track.releaseDate?.take(4))
            set(FieldKey.LYRICS, lyrics?.plain)
            if (coverFile != null) {
                try {
                    tag.deleteField(FieldKey.COVER_ART)
                } catch (e: Exception) {
                    // No existing cover to delete.
                }
                try {
                    tag.setField(ArtworkFactory.createArtworkFromFile(coverFile))
                } catch (e: Exception) {
                    // Cover is decoration, never a failure.
                }
            }
            AudioFileIO.write(audioFile)
            // Verify before replacing: the tagged copy must open and keep
            // a sane size, otherwise the untagged original wins.
            val verified = workFile.length() > 0 &&
                runCatching { AudioFileIO.read(workFile) }.isSuccess
            if (verified) {
                // Keep the original as a backup until the tagged copy is
                // safely in place, so a failed replace never destroys the
                // downloaded song.
                val backup = File(file.parentFile, file.nameWithoutExtension + ".bak." + ext)
                file.copyTo(backup, overwrite = true)
                try {
                    workFile.copyTo(file, overwrite = true)
                    check(file.length() > 0) { "tagged file vanished" }
                } catch (e: Exception) {
                    runCatching { backup.copyTo(file, overwrite = true) }
                    throw e
                } finally {
                    runCatching { backup.delete() }
                }
            }
        } catch (e: Exception) {
            // Untagged file still plays. Tagging must not fail a download.
        } finally {
            coverFile?.delete()
            runCatching { workFile.delete() }
        }
    }

    /**
     * Actual length of an audio file in seconds, read from its header.
     * Null when the container is unknown or unreadable. Used before a
     * download is accepted so a teaser or a truncated transfer can never
     * be saved as the song.
     */
    fun durationSeconds(file: File): Int? = try {
        AudioFileIO.read(file).audioHeader?.trackLength?.takeIf { it > 0 }
    } catch (e: Exception) {
        null
    }

    private suspend fun fetchCover(url: String?, dir: File?, http: HttpClient): File? {
        if (url.isNullOrBlank() || dir == null) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val bytes = http.getBytes(url, timeoutSec = 10) ?: return null
        if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return null
        // jaudiotagger sniffs the real format from the bytes, the extension
        // only needs to be plausible.
        val ext = when {
            bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
            bytes.size > 4 && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() -> "png"
            else -> "jpg"
        }
        return try {
            // Unique temp file: concurrent downloads in the same folder
            // must not share (and delete) each other's cover image.
            File.createTempFile("cover-", ".$ext", dir).apply { writeBytes(bytes) }
        } catch (e: Exception) {
            null
        }
    }
}
