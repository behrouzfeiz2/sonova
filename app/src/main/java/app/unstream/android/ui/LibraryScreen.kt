package app.unstream.android.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unstream.android.core.CollectionInfo
import app.unstream.android.core.Source
import app.unstream.android.core.Track
import app.unstream.android.data.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LibrarySort { RECENT, TITLE, ARTIST }

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    actions: UiActions,
    currentTrackId: String?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val refreshFailed by viewModel.refreshFailed.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    // The repository also scans on its own (startup, finished download),
    // so the spinner follows either source.
    val scanning = refreshing || scanState.isScanning
    val context = LocalContext.current
    var permissionTick by remember { mutableIntStateOf(0) }
    val audioGranted = remember(permissionTick) { audioPermissionGranted(context) }
    // Every library open and every return from system settings: recheck
    // the permission and rescan when the last scan went stale. A fresh
    // grant in settings rescans at once, the last scan only saw the
    // permission limited view however recent it was.
    var lastKnownGranted by remember { mutableStateOf<Boolean?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val nowGranted = audioPermissionGranted(context)
        permissionTick++
        if (nowGranted && lastKnownGranted == false) {
            viewModel.refresh()
        } else {
            viewModel.refreshIfStale()
        }
        lastKnownGranted = nowGranted
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionTick++
        viewModel.refresh()
    }
    // Ask once automatically when Library opens without the permission,
    // so a fresh install on a new ROM prompts instead of silently
    // showing an empty library. If denied, the grant button in the
    // empty state stays available and this never loops.
    var autoAsked by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(audioGranted) {
        if (!audioGranted && !autoAsked) {
            autoAsked = true
            permissionLauncher.launch(audioPermissionNames())
        }
    }
    val statsStore = remember(context) { AppGraph.stats(context) }
    val stats by statsStore.stats.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.RECENT) }

    val filtered by remember(tracks, query, sort) {
        derivedStateOf {
            val base = if (query.isBlank()) tracks else tracks.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.artistLine.contains(query, ignoreCase = true) ||
                    it.albumArtistLine.contains(query, ignoreCase = true) ||
                    (it.album?.contains(query, ignoreCase = true) == true)
            }
            when (sort) {
                LibrarySort.RECENT -> base.sortedByDescending { it.addedAt }
                LibrarySort.TITLE -> base.sortedBy { it.title.lowercase() }
                LibrarySort.ARTIST -> base.sortedBy { it.albumArtistLine.lowercase() }
            }
        }
    }
    // Only the visible grouping is computed, and keys are lowercased once.
    val albumGroups = remember(filtered, tab) {
        if (tab != 2) emptyList() else filtered
            .filter { !it.album.isNullOrBlank() }
            .groupBy { it.album.orEmpty() }
            .entries.map { it.key.lowercase() to it }.sortedBy { it.first }
            .map { it.second }
    }
    val artistGroups = remember(filtered, tab) {
        if (tab != 3) emptyList() else filtered
            .groupBy { s.artistDisplay(listOf(it.albumArtistLine)) }
            .entries.map { it.key.lowercase() to it }.sortedBy { it.first }
            .map { it.second }
    }

    val byId = remember(tracks) { tracks.associateBy { it.id } }
    fun fresh(snapshot: List<Track>): List<Track> =
        snapshot.map { byId[it.id] ?: it }
    val favoriteTracks = remember(stats, byId) {
        fresh(statsStore.favorites)
    }
    val recentTracks = remember(stats, byId) { fresh(statsStore.recentlyPlayed) }
    val mostTracks = remember(stats, byId) { fresh(statsStore.mostPlayed) }

    LazyColumn(state = viewModel.listState, modifier = modifier.fillMaxSize().background(headerBrush()), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "header") {
            Box(Modifier.fillMaxWidth()) {
                ScreenHeaderBloom()
                Column(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 18.dp).padding(top = 16.dp, bottom = 10.dp),
                ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.library, style = MaterialTheme.typography.headlineLargeEmphasized)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            s.trackCount(tracks.size), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val refreshInteraction = remember { MutableInteractionSource() }
                    val refreshShape = rememberPressShape(refreshInteraction, rest = 23.dp, pressed = 16.dp)
                    Box(
                        Modifier.size(46.dp)
                            .pressScale(refreshInteraction, 0.9f)
                            .clip(refreshShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(
                                interactionSource = refreshInteraction,
                                indication = LocalIndication.current,
                                enabled = !scanning,
                            ) { viewModel.refresh() },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (scanning) {
                            WavyCircularProgress(size = 24.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = s.refresh)
                        }
                    }
                }
                if (scanState.isScanning) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WavyCircularProgress(size = 22.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            s.scanningLibrary + " " + s.n(scanState.foundCount) + " " + s.foundSoFar,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!audioGranted && tracks.isNotEmpty()) {
                    // Downloads still show without the permission, but
                    // songs already on the phone stay hidden until it is
                    // granted, so keep the way in visible here too.
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                s.libraryNoPermission,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                s.libraryNoPermissionHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row {
                                Text(
                                    s.allowAccess,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            permissionLauncher.launch(audioPermissionNames())
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                )
                                Text(
                                    s.openSettings,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            runCatching {
                                                context.startActivity(
                                                    android.content.Intent(
                                                        android.provider.Settings
                                                            .ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        android.net.Uri.fromParts(
                                                            "package", context.packageName, null,
                                                        ),
                                                    ),
                                                )
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    ),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Search, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextField(
                            value = query, onValueChange = { query = it },
                            placeholder = { Text(s.searchLibrary, maxLines = 1) },
                            singleLine = true, modifier = Modifier.weight(1f),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                        )
                    }
                }
                if (tracks.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    // The big one: every local song, shuffled, one tap.
                    // Queue building runs off the main thread so a
                    // library of thousands never janks the tap.
                    PrimaryActionButton(
                        s.shuffleAll + " · " + s.trackCount(tracks.size),
                        Icons.Filled.Shuffle,
                        Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    ) {
                        val all = tracks
                        scope.launch {
                            val shuffled = withContext(Dispatchers.Default) {
                                all.shuffled()
                            }
                            actions.play(shuffled, 0)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    TonalActionButton(
                        s.playAll, Icons.Filled.PlayArrow, Modifier.fillMaxWidth(),
                        enabled = filtered.isNotEmpty(),
                    ) { actions.play(filtered, 0) }
                }
                }
            }
        }

        if (tracks.isEmpty()) {
            item(key = "empty") {
                when {
                    scanning -> SkeletonRows(count = 5)
                    !audioGranted -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        EmptyState(
                            Icons.Filled.LibraryMusic, s.libraryNoPermission,
                            s.libraryNoPermissionHint,
                            actionLabel = s.allowAccess,
                            onAction = { permissionLauncher.launch(audioPermissionNames()) },
                        )
                        Text(
                            s.openSettings, style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    runCatching {
                                        context.startActivity(
                                            android.content.Intent(
                                                android.provider.Settings
                                                    .ACTION_APPLICATION_DETAILS_SETTINGS,
                                                android.net.Uri.fromParts(
                                                    "package", context.packageName, null,
                                                ),
                                            ),
                                        )
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                    refreshFailed -> ErrorState(s.scanFailed, s.scanFailedHint, onRetry = {
                        viewModel.refresh()
                    })
                    else -> EmptyState(
                        Icons.Filled.LibraryMusic, s.libraryEmpty, s.libraryEmptyHint,
                        actionLabel = s.refresh,
                        onAction = { viewModel.refresh() },
                    )
                }
            }
            return@LazyColumn
        }

        item(key = "tabs") {
            Column {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(s.tracks, s.favorites, s.albums, s.artists).forEachIndexed { index, label ->
                        PillTab(label, selected = tab == index) { tab = index }
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        LibrarySort.RECENT to s.sortRecent,
                        LibrarySort.TITLE to s.sortTitle,
                        LibrarySort.ARTIST to s.sortArtist,
                    ).forEach { (value, label) ->
                        PillTab(label, selected = sort == value, tonal = true) { sort = value }
                    }
                }
            }
        }

        if (tab == 0 && query.isBlank() && recentTracks.isNotEmpty()) {
            item(key = "recentHeader") {
                SectionHeader(s.recentlyPlayed, count = recentTracks.size)
            }
            item(key = "recentRow") {
                TrackCardRow(recentTracks, currentTrackId, actions)
            }
        }
        if (tab == 0 && query.isBlank() && mostTracks.isNotEmpty()) {
            item(key = "mostHeader") {
                SectionHeader(s.mostPlayed, count = mostTracks.size)
            }
            item(key = "mostRow") {
                TrackCardRow(mostTracks, currentTrackId, actions)
            }
        }

        when (tab) {
            1 -> {
                if (favoriteTracks.isEmpty()) {
                    item(key = "favEmpty") {
                        EmptyState(
                            Icons.Filled.LibraryMusic, s.favorites,
                            s.libraryEmptyHint,
                        )
                    }
                } else {
                    itemsIndexed(
                        favoriteTracks,
                        key = { index, track -> "fav-$index-" + track.id },
                    ) { index, track ->
                        TrackRow(
                            track = track,
                            isCurrent = track.id == currentTrackId,
                            isPlaying = isPlaying,
                            showDownload = false,
                            showSourceBadge = false,
                            onClick = { actions.play(favoriteTracks, index) },
                            onLongClick = { actions.trackMenu(track) },
                        )
                    }
                }
            }
            0 -> {
                if (filtered.isEmpty()) {
                    item(key = "noMatch") { EmptyState(Icons.Filled.Search, s.nothingFound, s.nothingFoundHint) }
                } else {
                    itemsIndexed(filtered, key = { index, track -> "lib-$index-" + track.id }) { index, track ->
                        TrackRow(
                            track = track,
                            isCurrent = track.id == currentTrackId,
                            isPlaying = isPlaying,
                            showDownload = false,
                            showSourceBadge = false,
                            onClick = { actions.play(filtered, index) },
                            onLongClick = { actions.trackMenu(track) },
                        )
                    }
                }
            }
            2 -> items(albumGroups, key = { "alb-" + it.key }) { (album, group) ->
                GroupRow(
                    title = album,
                    subtitle = group.firstOrNull()?.let {
                        s.artistDisplay(listOf(it.albumArtistLine))
                    }.orEmpty(),
                    count = group.size,
                    artworkUrl = group.firstOrNull()?.artworkUrl,
                    round = false,
                ) {
                    actions.openCollection(
                        CollectionInfo(
                            id = "local-album-$album", title = album,
                            subtitle = group.firstOrNull()?.let { s.artistDisplay(it.artists) },
                            artworkUrl = group.firstOrNull()?.artworkUrl,
                            source = Source.LOCAL, tracks = group,
                            kind = CollectionInfo.Kind.ALBUM,
                        ),
                    )
                }
            }
            else -> items(artistGroups, key = { "art-" + it.key }) { (artist, group) ->
                GroupRow(
                    title = artist, subtitle = s.trackCount(group.size),
                    count = group.size,
                    artworkUrl = group.firstOrNull()?.artworkUrl,
                    round = true,
                ) {
                    actions.openCollection(
                        CollectionInfo(
                            id = "local-artist-$artist", title = artist,
                            subtitle = s.trackCount(group.size),
                            artworkUrl = group.firstOrNull()?.artworkUrl,
                            source = Source.LOCAL, tracks = group,
                            kind = CollectionInfo.Kind.ARTIST,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
fun PillTab(label: String, selected: Boolean, tonal: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val shape = rememberPressShape(interaction, rest = 24.dp, pressed = 16.dp)
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = when {
            selected && !tonal -> scheme.primary
            selected -> scheme.primaryContainer
            else -> scheme.surfaceContainerHigh
        },
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (selected) Color.Transparent else scheme.outlineVariant.copy(alpha = 0.45f),
        ),
        modifier = Modifier.heightIn(min = 44.dp)
            .pressScale(interaction, 0.94f)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
    ) {
        Text(
            label,
            style = if (selected) MaterialTheme.typography.labelLargeEmphasized
            else MaterialTheme.typography.labelLarge,
            color = when {
                selected && !tonal -> scheme.onPrimary
                selected -> scheme.onPrimaryContainer
                else -> scheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupRow(
    title: String,
    subtitle: String,
    count: Int,
    artworkUrl: String?,
    round: Boolean,
    onClick: () -> Unit,
) {
    val s = LocalStrings.current
    val interaction = remember { MutableInteractionSource() }
    val shape = rememberPressShape(interaction, rest = 22.dp, pressed = 15.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp)
            .pressScale(interaction, 0.98f)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(artworkUrl, 54.dp, corner = 14.dp, round = round)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(
                    s.n(count), style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}


/**
 * Permissions worth asking for together. Below API 29 the write
 * permission rides along because saving a download into Music/Unstream
 * needs it there, and asking once beats asking twice.
 */
fun audioPermissionNames(): Array<String> = when {
    android.os.Build.VERSION.SDK_INT >= 33 ->
        arrayOf(android.Manifest.permission.READ_MEDIA_AUDIO)
    android.os.Build.VERSION.SDK_INT < 29 -> arrayOf(
        android.Manifest.permission.READ_EXTERNAL_STORAGE,
        android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
    )
    else -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
}

/**
 * Read access only. Showing the library never needs the legacy write
 * permission, so a user who granted read but denied write on old
 * Android still sees every song on the phone.
 */
fun audioPermissionGranted(context: android.content.Context): Boolean {
    val readPermission = if (android.os.Build.VERSION.SDK_INT >= 33) {
        android.Manifest.permission.READ_MEDIA_AUDIO
    } else {
        android.Manifest.permission.READ_EXTERNAL_STORAGE
    }
    return androidx.core.content.ContextCompat.checkSelfPermission(
        context, readPermission,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
}

/** Horizontal artwork cards for recently and most played. */
@Composable
private fun TrackCardRow(
    rowTracks: List<Track>,
    currentTrackId: String?,
    actions: UiActions,
) {
    val s = LocalStrings.current
    androidx.compose.foundation.lazy.LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(rowTracks, key = { index, track -> "card-$index-" + track.id }) { index, track ->
            val interaction = remember { MutableInteractionSource() }
            Column(
                Modifier.width(120.dp)
                    .pressScale(interaction, 0.95f)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                    ) { actions.play(rowTracks, index) }
                    .padding(4.dp),
            ) {
                Artwork(track.artworkUrl, 112.dp, corner = 18.dp)
                Spacer(Modifier.height(6.dp))
                Text(
                    track.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (track.id == currentTrackId) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    s.artistDisplay(track.artists),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
