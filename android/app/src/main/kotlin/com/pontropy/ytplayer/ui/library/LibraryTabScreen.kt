package com.pontropy.ytplayer.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pontropy.ytplayer.data.AppSection
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.pontropy.ytplayer.data.MediaEntry
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.MetadataJsonParser
import com.pontropy.ytplayer.data.OnlineTrackBookmark
import com.pontropy.ytplayer.data.PlayStatEntry
import com.pontropy.ytplayer.data.UserPlaylist
import com.pontropy.ytplayer.ui.formatDurationMillis
import com.pontropy.ytplayer.ui.formatDurationSeconds
import com.pontropy.ytplayer.ui.formatFileSize

private enum class LibraryFilter(val label: String) {
    VIDEO("Все видео"),
    AUDIO("Все треки"),
    UNWATCHED("Недосмотренное"),
    FAVORITES("Избранное"),
    PLAYLISTS("Плейлисты"),
    RECENT("Недавние"),
    STATS("Топ / Статистика"),
}

private enum class LibrarySort(val label: String) {
    NEWEST("Сначала новые"),
    OLDEST("Сначала старые"),
    TITLE_ASC("По названию А–Я"),
    SIZE_DESC("По размеру"),
}

@Composable
fun LibraryTabScreen(
    activeSection: AppSection,
    entries: List<MediaEntry>,
    playlists: List<UserPlaylist>,
    activeMediaId: String?,
    onPlayFromList: (List<MediaEntry>, Int) -> Unit,
    onPlayNext: (MediaEntry) -> Unit,
    onEnqueueEnd: (MediaEntry) -> Unit = {},
    onToggleFavorite: (MediaEntry) -> Unit,
    onEditEntryTags: (entry: MediaEntry, title: String, artist: String, album: String) -> Unit,
    onOpenEqualizer: () -> Unit,
    onShareEntry: (MediaEntry) -> Unit,
    onDeleteEntry: (MediaEntry) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddEntryToPlaylist: (playlistId: String, entryId: String) -> Unit,
    onRemoveEntryFromPlaylist: (playlistId: String, entryId: String) -> Unit,
    onOpenLanSync: () -> Unit = {},
    onlineBookmarks: List<OnlineTrackBookmark> = emptyList(),
    playStats: List<PlayStatEntry> = emptyList(),
    listeningDays: Map<Long, List<Long>> = emptyMap(),
    onPlayOnlineBookmark: (OnlineTrackBookmark) -> Unit = {},
    onToggleOnlineFavoriteBookmark: (OnlineTrackBookmark) -> Unit = {},
    onRenamePlaylist: (playlistId: String, newName: String) -> Unit = { _, _ -> },
    onReorderPlaylistEntry: (playlistId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    onExportPlaylistM3u: (playlistId: String) -> Unit = {},
    onImportPlaylistM3u: () -> Unit = {},
    onClearPlayStats: () -> Unit = {},
    onEditEntryTagsExtended: ((entry: MediaEntry, title: String, artist: String, album: String, genre: String, year: String, trackNumber: String, coverLocalPath: String?) -> Unit)? = null,
    onPickCoverImage: (((String) -> Unit) -> Unit)? = null,
    onRemoveOnlineBookmarkFromPlaylist: ((playlistId: String, OnlineTrackBookmark) -> Unit)? = null,
    onPickCoverForEntry: ((entryId: String) -> Unit)? = null,
    pickedCoverEvent: Pair<String, String>? = null,
    onConsumePickedCover: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val defaultFilter = if (activeSection == AppSection.MUSIC) LibraryFilter.AUDIO else LibraryFilter.VIDEO
    var selectedFilter by rememberSaveable(activeSection, key = "lib_filter_${activeSection.id}") { mutableStateOf(defaultFilter) }
    var selectedArtist by rememberSaveable(activeSection, key = "lib_artist_${activeSection.id}") { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortMode by rememberSaveable { mutableStateOf(LibrarySort.NEWEST) }
    var showSortMenu by remember { mutableStateOf(false) }

    var activePlaylistId by rememberSaveable(activeSection, key = "lib_pl_${activeSection.id}") { mutableStateOf<String?>(null) }
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var renamePlaylistTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    var renamePlaylistInput by rememberSaveable { mutableStateOf("") }
    var addToPlaylistTarget by remember { mutableStateOf<MediaEntry?>(null) }
    var editTagsEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    var editTitleInput by rememberSaveable { mutableStateOf("") }
    var editArtistInput by rememberSaveable { mutableStateOf("") }
    var editAlbumInput by rememberSaveable { mutableStateOf("") }
    var editGenreInput by rememberSaveable { mutableStateOf("") }
    var editYearInput by rememberSaveable { mutableStateOf("") }
    var editTrackNumberInput by rememberSaveable { mutableStateOf("") }
    var editCoverLocalPath by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = selectedFilter == LibraryFilter.PLAYLISTS && activePlaylistId != null) {
        activePlaylistId = null
    }

    LaunchedEffect(pickedCoverEvent, editTagsEntryId) {
        val ev = pickedCoverEvent ?: return@LaunchedEffect
        if (ev.first == editTagsEntryId) {
            editCoverLocalPath = ev.second
            onConsumePickedCover()
        } else if (editTagsEntryId == null) {
            onConsumePickedCover()
        }
    }

    val sectionEntries = remember(entries, activeSection) {
        if (activeSection == AppSection.MUSIC) {
            entries.filter { it.isAudioOnly }
        } else {
            entries.filter { !it.isAudioOnly }
        }
    }
    val visibleFilters = remember(activeSection) {
        if (activeSection == AppSection.MUSIC) {
            listOf(
                LibraryFilter.AUDIO,
                LibraryFilter.FAVORITES,
                LibraryFilter.PLAYLISTS,
                LibraryFilter.RECENT,
                LibraryFilter.STATS,
            )
        } else {
            listOf(LibraryFilter.VIDEO, LibraryFilter.UNWATCHED, LibraryFilter.FAVORITES, LibraryFilter.PLAYLISTS)
        }
    }

    LaunchedEffect(activeSection, visibleFilters) {
        if (selectedFilter !in visibleFilters) {
            selectedFilter = defaultFilter
        }
    }

    val allEntryMap = remember(entries) { entries.associateBy { it.id } }
    val editTagsTarget = editTagsEntryId?.let { allEntryMap[it] }

    val activePlaylist = playlists.firstOrNull { it.id == activePlaylistId }

    val distinctArtists = remember(sectionEntries) {
        sectionEntries.map { it.artist.trim() }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
    }
    LaunchedEffect(distinctArtists) {
        val current = selectedArtist
        if (current != null && distinctArtists.none { it.equals(current, ignoreCase = true) }) {
            selectedArtist = null
        }
    }

    val filtered = remember(sectionEntries, selectedFilter, selectedArtist, searchQuery, sortMode, playStats) {
        val base = when (selectedFilter) {
            LibraryFilter.VIDEO -> sectionEntries
            LibraryFilter.AUDIO -> sectionEntries
            LibraryFilter.UNWATCHED -> sectionEntries.filter {
                it.durationSeconds <= 0 ||
                    it.lastPositionMs < (it.durationSeconds * 1000L * 0.85f).toLong()
            }
            LibraryFilter.FAVORITES -> sectionEntries.filter { it.isFavorite }
            LibraryFilter.PLAYLISTS, LibraryFilter.STATS -> emptyList()
            LibraryFilter.RECENT -> {
                val statOrder = playStats.sortedByDescending { it.lastPlayedAtMillis }.map { it.mediaKey }
                sectionEntries.sortedWith(
                    compareBy<MediaEntry> { entry ->
                        val vid = MetadataJsonParser.extractYouTubeVideoId(entry.sourceUrl)
                        val pos = statOrder.indexOfFirst { mk ->
                            mk.equals(vid, true) ||
                                mk.equals(entry.id, true) ||
                                mk.equals(entry.fileName, true) ||
                                entry.filePath.endsWith(mk, true) ||
                                entry.fileName.contains(mk, true) ||
                                entry.title.equals(mk, true)
                        }
                        if (pos >= 0) pos else Int.MAX_VALUE
                    }.thenByDescending { it.createdAtMillis },
                )
            }
        }.let { list ->
            val artist = selectedArtist
            if (artist.isNullOrBlank()) list else list.filter { it.artist.trim().equals(artist, ignoreCase = true) }
        }
        val searched = if (searchQuery.isBlank()) {
            base
        } else {
            val q = searchQuery.trim()
            base.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.artist.contains(q, ignoreCase = true) ||
                    it.album.contains(q, ignoreCase = true) ||
                    it.extension.contains(q, ignoreCase = true)
            }
        }
        if (selectedFilter == LibraryFilter.RECENT) {
            searched
        } else {
            when (sortMode) {
                LibrarySort.NEWEST -> searched.sortedByDescending { it.createdAtMillis }
                LibrarySort.OLDEST -> searched.sortedBy { it.createdAtMillis }
                LibrarySort.TITLE_ASC -> searched.sortedBy { it.title.lowercase() }
                LibrarySort.SIZE_DESC -> searched.sortedByDescending { it.fileSizeBytes }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Filter chips + Music Equalizer shortcut
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(visibleFilters) { filter ->
                val count = when (filter) {
                    LibraryFilter.VIDEO, LibraryFilter.AUDIO, LibraryFilter.RECENT -> sectionEntries.size
                    LibraryFilter.UNWATCHED -> sectionEntries.count {
                        it.durationSeconds <= 0 ||
                            it.lastPositionMs < (it.durationSeconds * 1000L * 0.85f).toLong()
                    }
                    LibraryFilter.FAVORITES -> sectionEntries.count { it.isFavorite } +
                        if (activeSection == AppSection.MUSIC) onlineBookmarks.count { it.isFavorite } else 0
                    LibraryFilter.PLAYLISTS -> playlists.size
                    LibraryFilter.STATS -> playStats.size
                }
                FilterChip(
                    selected = selectedFilter == filter,
                    onClick = {
                        selectedFilter = filter
                        if (filter != LibraryFilter.PLAYLISTS) activePlaylistId = null
                    },
                    label = { Text("${filter.label} ($count)") },
                )
            }
            if (activeSection == AppSection.MUSIC) {
                item { DuplicateAction(sectionEntries) }
                item {
                    FilterChip(
                        selected = false,
                        onClick = onOpenEqualizer,
                        leadingIcon = {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("EQ") },
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = onOpenLanSync,
                        leadingIcon = {
                            Icon(
                                Icons.Default.Wifi,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("С ПК (Wi-Fi)") },
                    )
                }
            }
        }

        if (selectedFilter == LibraryFilter.STATS) {
            val totalPlays = playStats.sumOf { it.playCount }
            val totalMinutes = (playStats.sumOf { it.totalSeconds } / 60L).toInt()
            val topStats = remember(playStats) {
                playStats.sortedWith(compareByDescending<PlayStatEntry> { it.playCount }.thenByDescending { it.totalSeconds }).take(30)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Прослушивания", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "Всего запусков: $totalPlays • Время: $totalMinutes мин",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (playStats.isNotEmpty()) {
                            TextButton(onClick = onClearPlayStats) { Text("Сброс") }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (span in listOf(7, 30, 365)) {
                        val (plays, seconds) = com.pontropy.ytplayer.data.ListeningDays.totals(
                            listeningDays, System.currentTimeMillis() / 86400000L, span)
                        Column {
                            Text("$span дней", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text("${seconds / 60} мин", fontWeight = FontWeight.Bold)
                            Text("▶ $plays", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (topStats.isEmpty()) {
                    EmptyMessage(
                        "Статистика пока пуста",
                        "Слушайте музыку или видео больше 10 секунд — здесь появится ваш Топ треков.",
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(topStats, key = { idx, it -> "${idx}_${it.mediaKey}" }) { idx, st ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        "#${idx + 1}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(st.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (st.artist.isNotBlank()) {
                                            Text(st.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                        }
                                    }
                                    Text(
                                        "${st.playCount}× • ${(st.totalSeconds / 60L)}м",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (selectedFilter == LibraryFilter.PLAYLISTS) {
            if (activePlaylist != null) {
                val resolvedPairs = activePlaylist.entryIds.mapIndexedNotNull { rawIdx, eid ->
                    allEntryMap[eid]?.let { rawIdx to it }
                }
                val plLocalEntries = resolvedPairs.map { it.second }
                val plOnlineBookmarks = onlineBookmarks.filter { activePlaylist.id in it.playlistIds }
                val combinedPlayQueue = plLocalEntries + plOnlineBookmarks.map(::onlineBookmarkToQueueEntry)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { activePlaylistId = null }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                    }
                    Text(
                        text = "${activePlaylist.name} (${combinedPlayQueue.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = {
                        renamePlaylistTarget = activePlaylist
                        renamePlaylistInput = activePlaylist.name
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = "Переименовать")
                    }
                    IconButton(onClick = { onExportPlaylistM3u(activePlaylist.id) }) {
                        Icon(Icons.Default.FileUpload, contentDescription = "Экспорт .m3u8")
                    }
                    if (combinedPlayQueue.isNotEmpty()) {
                        TextButton(onClick = { onPlayFromList(combinedPlayQueue, 0) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Text("Играть")
                        }
                    }
                }

                if (combinedPlayQueue.isEmpty()) {
                    EmptyMessage(
                        "В плейлисте пока пусто",
                        "Добавляйте треки и видео через меню (⋮) любой карточки в медиатеке.",
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(resolvedPairs, key = { idx, pair -> "${activePlaylist.id}_${pair.second.id}_$idx" }) { index, pair ->
                            val rawIdx = pair.first
                            val entry = pair.second
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Column {
                                    if (index > 0) {
                                        IconButton(
                                            onClick = {
                                                onReorderPlaylistEntry(activePlaylist.id, rawIdx, resolvedPairs[index - 1].first)
                                            },
                                            modifier = Modifier.size(26.dp),
                                        ) {
                                            Icon(Icons.Default.ArrowUpward, contentDescription = "Выше", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (index < resolvedPairs.lastIndex) {
                                        IconButton(
                                            onClick = {
                                                onReorderPlaylistEntry(activePlaylist.id, rawIdx, resolvedPairs[index + 1].first)
                                            },
                                            modifier = Modifier.size(26.dp),
                                        ) {
                                            Icon(Icons.Default.ArrowDownward, contentDescription = "Ниже", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                                Box(modifier = Modifier.weight(1f)) {
                                    MediaEntryCard(
                                        entry = entry,
                                        isPlayingCurrent = entry.id == activeMediaId,
                                        onClick = { onPlayFromList(combinedPlayQueue, index) },
                                        onPlayNext = { onPlayNext(entry) },
                                        onEnqueueEnd = { onEnqueueEnd(entry) },
                                        onToggleFavorite = { onToggleFavorite(entry) },
                                        onAddToPlaylist = { addToPlaylistTarget = entry },
                                        onEditTags = if (entry.isAudioOnly) {
                                            {
                                                editTagsEntryId = entry.id
                                                editTitleInput = entry.title
                                                editArtistInput = entry.artist
                                                editAlbumInput = entry.album
                                                editGenreInput = entry.genre
                                                editYearInput = entry.year
                                                editTrackNumberInput = entry.trackNumber
                                                editCoverLocalPath = null
                                            }
                                        } else null,
                                        onShare = { onShareEntry(entry) },
                                        onDelete = { onRemoveEntryFromPlaylist(activePlaylist.id, entry.id) },
                                        deleteLabel = "Убрать из плейлиста",
                                    )
                                }
                            }
                        }
                        itemsIndexed(plOnlineBookmarks, key = { idx, bm -> "${activePlaylist.id}_ol_${bm.id}_$idx" }) { bmIdx, bm ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPlayFromList(combinedPlayQueue, plLocalEntries.size + bmIdx) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            bm.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            listOfNotNull(
                                                bm.artist.takeIf { it.isNotBlank() },
                                                "Онлайн · ${MediaPlatform.fromId(bm.platform).badge}",
                                            ).joinToString(" • "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    if (onRemoveOnlineBookmarkFromPlaylist != null) {
                                        IconButton(onClick = { onRemoveOnlineBookmarkFromPlaylist(activePlaylist.id, bm) }) {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = "Убрать из плейлиста",
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Локальные плейлисты",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = onImportPlaylistM3u,
                            shape = MaterialTheme.shapes.small,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(".m3u")
                        }
                        Button(
                            onClick = { showCreatePlaylistDialog = true },
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Создать")
                        }
                    }
                }

                if (playlists.isEmpty()) {
                    EmptyMessage(
                        "Плейлистов пока нет",
                        "Создайте плейлист, чтобы собирать музыку или подборки видео для офлайн-плеера.",
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            val plLocal = pl.entryIds.mapNotNull { allEntryMap[it] }
                            val plOnline = onlineBookmarks.filter { pl.id in it.playlistIds }
                            val plCombined = plLocal + plOnline.map(::onlineBookmarkToQueueEntry)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { activePlaylistId = pl.id },
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        Icons.Default.QueueMusic,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            pl.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            "Элементов: ${plCombined.size}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (plCombined.isNotEmpty()) {
                                        IconButton(onClick = { onPlayFromList(plCombined, 0) }) {
                                            Icon(
                                                Icons.Default.PlayArrow,
                                                contentDescription = "Воспроизвести",
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Удалить плейлист",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Search & Sort row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.small,
                    singleLine = true,
                    placeholder = { Text("Поиск по названию, автору...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Очистить")
                            }
                        }
                    },
                )

                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.Default.Sort, contentDescription = "Сортировка")
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        LibrarySort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        option.label,
                                        fontWeight = if (option == sortMode) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    sortMode = option
                                    showSortMenu = false
                                },
                            )
                        }
                    }
                }
            }

            if (distinctArtists.size >= 2) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedArtist == null,
                            onClick = { selectedArtist = null },
                            label = { Text("Все авторы") },
                        )
                    }
                    items(distinctArtists) { artist ->
                        FilterChip(
                            selected = selectedArtist == artist,
                            onClick = {
                                selectedArtist = if (selectedArtist == artist) null else artist
                            },
                            label = {
                                Text(
                                    text = artist,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }

            val favOnline = remember(onlineBookmarks, selectedFilter, activeSection, selectedArtist, searchQuery) {
                if (selectedFilter == LibraryFilter.FAVORITES && activeSection == AppSection.MUSIC) {
                    val q = searchQuery.trim().lowercase()
                    onlineBookmarks.filter { bm ->
                        bm.isFavorite &&
                            (selectedArtist == null || bm.artist.equals(selectedArtist, ignoreCase = true)) &&
                            (q.isBlank() ||
                                bm.title.contains(q, ignoreCase = true) ||
                                bm.artist.contains(q, ignoreCase = true) ||
                                bm.album.contains(q, ignoreCase = true))
                    }
                } else {
                    emptyList()
                }
            }

            if (filtered.isEmpty() && favOnline.isEmpty()) {
                EmptyMessage(
                    if (searchQuery.isNotBlank()) "Ничего не найдено"
                    else if (activeSection == AppSection.MUSIC) "Музыкальная медиатека пуста" else "Видео-медиатека пуста",
                    if (activeSection == AppSection.MUSIC) {
                        "Скачанные треки из YouTube Music, SoundCloud и Spotify (.mp3 / .flac / .m4a / .opus) появятся здесь."
                    } else {
                        "Скачанные ролики (.mp4) появятся здесь для офлайн-просмотра."
                    },
                )
            } else {
                if (activeSection == AppSection.MUSIC && filtered.size >= 2) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Треков: ${filtered.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilledTonalButton(
                            onClick = { onPlayFromList(filtered, 0) },
                            shape = MaterialTheme.shapes.small,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Воспроизвести всё")
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (selectedFilter == LibraryFilter.FAVORITES && activeSection == AppSection.MUSIC) {
                        items(favOnline, key = { "ol_fav_${it.id}" }) { bm ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPlayOnlineBookmark(bm) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(bm.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            listOfNotNull(bm.artist.takeIf { it.isNotBlank() }, "Онлайн").joinToString(" • "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    IconButton(onClick = { onToggleOnlineFavoriteBookmark(bm) }) {
                                        Icon(Icons.Default.Star, contentDescription = "Убрать", tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                    itemsIndexed(filtered, key = { _, item -> item.id }) { index, entry ->
                        val isCurrent = entry.id == activeMediaId
                        MediaEntryCard(
                            entry = entry,
                            isPlayingCurrent = isCurrent,
                            onClick = { onPlayFromList(filtered, index) },
                            onPlayNext = { onPlayNext(entry) },
                            onEnqueueEnd = { onEnqueueEnd(entry) },
                            onToggleFavorite = { onToggleFavorite(entry) },
                            onAddToPlaylist = { addToPlaylistTarget = entry },
                                        onEditTags = if (entry.isAudioOnly) {
                                            {
                                                editTagsEntryId = entry.id
                                                editTitleInput = entry.title
                                                editArtistInput = entry.artist
                                                editAlbumInput = entry.album
                                                editGenreInput = entry.genre
                                                editYearInput = entry.year
                                                editTrackNumberInput = entry.trackNumber
                                                editCoverLocalPath = null
                                            }
                                        } else null,
                            onShare = { onShareEntry(entry) },
                            onDelete = { onDeleteEntry(entry) },
                            deleteLabel = "Удалить",
                        )
                    }
                }
            }
        }
    }

    if (showCreatePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            title = { Text("Новый плейлист") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    shape = MaterialTheme.shapes.small,
                    label = { Text("Название") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCreatePlaylist(newPlaylistName)
                        newPlaylistName = ""
                        showCreatePlaylistDialog = false
                    },
                    enabled = newPlaylistName.trim().isNotEmpty(),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text("Создать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Отмена")
                }
            },
        )
    }

    addToPlaylistTarget?.let { targetEntry ->
        AlertDialog(
            onDismissRequest = { addToPlaylistTarget = null },
            title = { Text("Добавить в плейлист") },
            text = {
                if (playlists.isEmpty()) {
                    Text("Сначала создайте плейлист во вкладке «Плейлисты».")
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        playlists.forEach { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onAddEntryToPlaylist(pl.id, targetEntry.id)
                                        addToPlaylistTarget = null
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Default.PlaylistAdd, contentDescription = null)
                                Text(pl.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (playlists.isEmpty()) {
                    TextButton(
                        onClick = {
                            addToPlaylistTarget = null
                            showCreatePlaylistDialog = true
                        }
                    ) {
                        Text("Создать плейлист")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { addToPlaylistTarget = null }) {
                    Text("Закрыть")
                }
            },
        )
    }

    editTagsTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { editTagsEntryId = null },
            title = { Text("Теги и обложка") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onPickCoverForEntry != null || onPickCoverImage != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                val previewModel = editCoverLocalPath ?: target.thumbnailUrl
                                if (!previewModel.isNullOrBlank()) {
                                    AsyncImage(
                                        model = previewModel,
                                        contentDescription = "Обложка",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(Icons.Default.Image, contentDescription = null)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    if (onPickCoverForEntry != null) {
                                        onPickCoverForEntry(target.id)
                                    } else {
                                        onPickCoverImage?.invoke { pickedPath ->
                                            editCoverLocalPath = pickedPath
                                        }
                                    }
                                },
                            ) {
                                Text(if (editCoverLocalPath != null) "Обложка выбрана" else "Выбрать обложку")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = editTitleInput,
                        onValueChange = { editTitleInput = it },
                        label = { Text("Название трека") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editArtistInput,
                        onValueChange = { editArtistInput = it },
                        label = { Text("Исполнитель") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editAlbumInput,
                        onValueChange = { editAlbumInput = it },
                        label = { Text("Альбом") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editGenreInput,
                        onValueChange = { editGenreInput = it },
                        label = { Text("Жанр") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = editYearInput,
                            onValueChange = { editYearInput = it },
                            label = { Text("Год") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = editTrackNumberInput,
                            onValueChange = { editTrackNumberInput = it },
                            label = { Text("№ трека") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (onEditEntryTagsExtended != null) {
                            onEditEntryTagsExtended(
                                target,
                                editTitleInput,
                                editArtistInput,
                                editAlbumInput,
                                editGenreInput,
                                editYearInput,
                                editTrackNumberInput,
                                editCoverLocalPath,
                            )
                        } else {
                            onEditEntryTags(target, editTitleInput, editArtistInput, editAlbumInput)
                        }
                        editTagsEntryId = null
                    },
                    enabled = editTitleInput.trim().isNotEmpty(),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { editTagsEntryId = null }) {
                    Text("Отмена")
                }
            },
        )
    }

    renamePlaylistTarget?.let { targetPl ->
        AlertDialog(
            onDismissRequest = { renamePlaylistTarget = null },
            title = { Text("Переименовать плейлист") },
            text = {
                OutlinedTextField(
                    value = renamePlaylistInput,
                    onValueChange = { renamePlaylistInput = it },
                    label = { Text("Новое название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenamePlaylist(targetPl.id, renamePlaylistInput)
                        renamePlaylistTarget = null
                    },
                    enabled = renamePlaylistInput.trim().isNotEmpty(),
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamePlaylistTarget = null }) {
                    Text("Отмена")
                }
            },
        )
    }
}

private fun onlineBookmarkToQueueEntry(bm: OnlineTrackBookmark): MediaEntry = MediaEntry(
    id = "stream_${bm.id}",
    title = bm.title,
    artist = bm.artist,
    album = bm.album,
    sourcePlatform = bm.platform,
    sourceUrl = bm.url,
    filePath = "",
    fileName = "${bm.title}.m4a",
    thumbnailUrl = bm.thumbnailUrl,
    durationSeconds = bm.durationSeconds,
    qualityLabel = MediaPlatform.fromId(bm.platform).badge,
    audioLabel = "Онлайн",
    isAudioOnly = true,
    fileSizeBytes = 0L,
    createdAtMillis = 0L,
    isRemoteStream = true,
)

@Composable
private fun EmptyMessage(title: String, subtitle: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MediaEntryCard(
    entry: MediaEntry,
    isPlayingCurrent: Boolean,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onEnqueueEnd: () -> Unit = {},
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onEditTags: (() -> Unit)? = null,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    deleteLabel: String,
) {
    var showMenu by remember { mutableStateOf(false) }
    var tools by remember(entry.id) { mutableStateOf(false) }
    if (tools) FileTools(entry, onClose = { tools=false })

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (isPlayingCurrent) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 80.dp, height = 56.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (!entry.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = entry.thumbnailUrl,
                        contentDescription = entry.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        if (entry.isAudioOnly) Icons.Default.MusicNote else Icons.Default.VideoFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                    if (isPlayingCurrent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Equalizer,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    val totalMs = entry.durationSeconds * 1000L
                    if (entry.durationSeconds >= 60 && entry.lastPositionMs > 5_000L && totalMs > 0L) {
                        val frac = (entry.lastPositionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(3.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subMeta = buildList {
                        if (entry.artist.isNotBlank()) add(entry.artist)
                        if (entry.album.isNotBlank() && entry.album != entry.title) add(entry.album)
                    }.joinToString(" • ")
                    if (subMeta.isNotBlank()) {
                        Text(
                            text = subMeta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = entry.extension,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (entry.isAudioOnly && entry.sourcePlatform.isNotBlank() && entry.sourcePlatform != "youtube") {
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            ) {
                                Text(
                                    text = if (entry.sourcePlatform=="local") "Локально" else MediaPlatform.fromId(entry.sourcePlatform).badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    val details = buildList {
                        if (entry.durationSeconds > 0) add(formatDurationSeconds(entry.durationSeconds))
                        add(formatFileSize(entry.fileSizeBytes))
                    }.joinToString(" • ")
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val totalMsForLabel = entry.durationSeconds * 1000L
                    if (entry.durationSeconds >= 60 &&
                        entry.lastPositionMs in 5_000L until (totalMsForLabel - 8_000L)
                    ) {
                        Text(
                            text = "Продолжить с ${formatDurationMillis(entry.lastPositionMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (entry.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = "Избранное",
                        tint = if (entry.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box {
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Меню",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Играть следующим") },
                            leadingIcon = { Icon(Icons.Default.PlaylistPlay, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onPlayNext()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("В конец очереди") },
                            leadingIcon = { Icon(Icons.Default.QueueMusic, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onEnqueueEnd()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("В плейлист...") },
                            leadingIcon = { Icon(Icons.Default.PlaylistAdd, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onAddToPlaylist()
                            },
                        )
                        if (!entry.isRemoteStream) DropdownMenuItem(
                    text = { Text(if (entry.isAudioOnly) "Найти теги и обложку" else "Звук, главы и клипы") },
                    onClick = { showMenu=false; tools=true },
                )
                if (onEditTags != null) {
                            DropdownMenuItem(
                                text = { Text("Редактировать теги") },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onEditTags()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Поделиться") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onShare()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(deleteLabel, color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                showMenu = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}
