package com.pontropy.ytplayer.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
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
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.MusicAlbumProfile
import com.pontropy.ytplayer.data.MusicAlbumSummary
import com.pontropy.ytplayer.data.MusicArtistProfile
import com.pontropy.ytplayer.data.MusicArtistSummary
import com.pontropy.ytplayer.data.MusicArtistUiState
import com.pontropy.ytplayer.data.SearchResultEntry
import com.pontropy.ytplayer.ui.formatDurationSeconds

internal enum class MusicArtistTab(val label: String) {
    POPULAR("Популярное"),
    NEW("Новое"),
    ALBUMS("Альбомы"),
}

/** Compact rich artist card displayed at the top of music search results (mirrors YouTube's channel card). */
@Composable
internal fun MusicArtistHeaderCard(
    artist: MusicArtistSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ChannelBannerStrip(
                bannerUrl = artist.bannerUrl ?: artist.avatarUrl,
                height = 72.dp,
                badgeText = if (artist.source == MediaPlatform.SPOTIFY) "Spotify" else "Исполнитель",
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ChannelAvatar(
                    avatarUrl = artist.avatarUrl,
                    title = artist.name,
                    size = 56.dp,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = artist.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            Icons.Default.Verified,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    val primaryStat = artist.monthlyListenersText.ifBlank { artist.statsLine }
                    if (primaryStat.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Default.Headphones,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = primaryStat,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (artist.monthlyListenersText.isNotBlank() && artist.subscriberCountText.isNotBlank()) {
                        Text(
                            text = artist.subscriberCountText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Открыть",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MusicAlbumCarouselTile(
    album: MusicAlbumSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier
            .width(136.dp)
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (!album.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = album.thumbnailUrl,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        Icons.Default.Album,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = album.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOf(
                if (album.isSingleOrEp) "Сингл/EP" else "Альбом",
                album.yearText,
            ).filter { it.isNotBlank() }.joinToString(" • ")
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun MusicAlbumListRow(
    album: MusicAlbumSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (!album.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = album.thumbnailUrl,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        Icons.Default.Album,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = album.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    add(if (album.isSingleOrEp) "Сингл / EP" else "Альбом")
                    if (album.artist.isNotBlank()) add(album.artist)
                    if (album.yearText.isNotBlank()) add(album.yearText)
                    if (album.trackCountText.isNotBlank()) add(album.trackCountText)
                }.joinToString(" • ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Icon(
                Icons.Default.ChevronRight,
                contentDescription = "Открыть альбом",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun MusicArtistProfileScreen(
    state: MusicArtistUiState,
    onRetryArtist: (MusicArtistSummary) -> Unit,
    onCloseAlbum: () -> Unit,
    onOpenAlbum: (MusicAlbumSummary) -> Unit,
    onPlayTrack: (SearchResultEntry) -> Unit,
    onProbeDownloadTrack: (SearchResultEntry) -> Unit,
    onDownloadBatchTracks: (List<SearchResultEntry>) -> Unit,
    onSendToUrl: (SearchResultEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        MusicArtistUiState.Closed -> Unit
        is MusicArtistUiState.Loading -> {
            Column(modifier = modifier.fillMaxSize()) {
                MusicArtistHeaderCard(
                    artist = state.summary,
                    onClick = {},
                    modifier = Modifier.padding(16.dp),
                )
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Загружаем профиль, статистику и альбомы...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        is MusicArtistUiState.Error -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                MusicArtistHeaderCard(artist = state.summary, onClick = {})
                Spacer(Modifier.height(16.dp))
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { onRetryArtist(state.summary) },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text("Повторить")
                }
            }
        }

        is MusicArtistUiState.Loaded -> {
            val selectedAlbum = state.selectedAlbum
            if (selectedAlbum != null) {
                AlbumTracklistView(
                    albumProfile = selectedAlbum,
                    isLoading = state.isAlbumLoading,
                    errorText = state.albumError,
                    isStandalone = state.standaloneAlbum,
                    onBackToArtist = onCloseAlbum,
                    onRetryAlbum = { onOpenAlbum(selectedAlbum.summary) },
                    onPlayTrack = onPlayTrack,
                    onProbeDownloadTrack = onProbeDownloadTrack,
                    onDownloadAlbumAll = {
                        if (selectedAlbum.tracks.isNotEmpty()) {
                            onDownloadBatchTracks(selectedAlbum.tracks)
                        }
                    },
                    modifier = modifier,
                )
            } else {
                ArtistProfileTabsContent(
                    profile = state.profile,
                    onOpenAlbum = onOpenAlbum,
                    onPlayTrack = onPlayTrack,
                    onProbeDownloadTrack = onProbeDownloadTrack,
                    onDownloadBatchTracks = onDownloadBatchTracks,
                    onSendToUrl = onSendToUrl,
                    modifier = modifier,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistProfileTabsContent(
    profile: MusicArtistProfile,
    onOpenAlbum: (MusicAlbumSummary) -> Unit,
    onPlayTrack: (SearchResultEntry) -> Unit,
    onProbeDownloadTrack: (SearchResultEntry) -> Unit,
    onDownloadBatchTracks: (List<SearchResultEntry>) -> Unit,
    onSendToUrl: (SearchResultEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by rememberSaveable(profile.summary.id) { mutableStateOf(MusicArtistTab.POPULAR) }
    var isBioExpanded by rememberSaveable(profile.summary.id) { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Rich Artist Banner + Monthly Listeners & Subscribers Stats Card
        item(key = "artist_full_header") {
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChannelBannerStrip(
                        bannerUrl = profile.summary.bannerUrl ?: profile.summary.avatarUrl,
                        height = 112.dp,
                        badgeText = "Статистика артиста",
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ChannelAvatar(
                                avatarUrl = profile.summary.avatarUrl,
                                title = profile.summary.name,
                                size = 66.dp,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = profile.summary.name,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Icon(
                                        Icons.Default.Verified,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }

                        // Stats pills: Monthly Listeners / Subscribers / Deezer Fans
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (profile.summary.monthlyListenersText.isNotBlank()) {
                                ArtistStatPill(
                                    text = profile.summary.monthlyListenersText,
                                    highlighted = true,
                                )
                            }
                            if (profile.summary.subscriberCountText.isNotBlank()) {
                                ArtistStatPill(
                                    text = profile.summary.subscriberCountText,
                                    highlighted = false,
                                )
                            }
                            if (profile.deezerFansText.isNotBlank()) {
                                ArtistStatPill(
                                    text = profile.deezerFansText,
                                    highlighted = false,
                                )
                            }
                        }

                        if (profile.description.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { isBioExpanded = !isBioExpanded },
                            ) {
                                Text(
                                    text = profile.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (isBioExpanded) 10 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    Text(
                                        text = if (isBioExpanded) "Скрыть" else "Об исполнителе",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Icon(
                                        imageVector = if (isBioExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Tabs: Популярное | Новое | Альбомы
        item(key = "discography") {
            DiscographyAction(profile, onDownloadBatchTracks)
        }

        item(key = "artist_tabs") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MusicArtistTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        val tabWeight = when (tab) {
                            MusicArtistTab.POPULAR -> 1.24f
                            MusicArtistTab.NEW -> 0.84f
                            MusicArtistTab.ALBUMS -> 1.0f
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { activeTab = tab },
                            modifier = Modifier.weight(tabWeight),
                            shape = MaterialTheme.shapes.small,
                            label = {
                                Text(
                                    text = tab.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                        )
                    }
                }
            }
        }

        when (activeTab) {
            MusicArtistTab.POPULAR -> {
                if (profile.popularTracks.isEmpty()) {
                    item(key = "empty_pop") {
                        Text(
                            text = "Популярные треки пока недоступны",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                } else {
                    item(key = "pop_actions") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = { onPlayTrack(profile.popularTracks.first()) },
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Слушать топ")
                            }
                            OutlinedButton(
                                onClick = { onDownloadBatchTracks(profile.popularTracks.take(5)) },
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Скачать топ-5")
                            }
                        }
                    }

                    itemsIndexed(
                        items = profile.popularTracks,
                        key = { idx, tr -> "pop_${idx}_${tr.id}" },
                    ) { index, track ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            NumberedArtistTrackRow(
                                rank = index + 1,
                                entry = track,
                                onPlayOnline = { onPlayTrack(track) },
                                onDownload = { onProbeDownloadTrack(track) },
                            )
                        }
                    }
                }
            }

            MusicArtistTab.NEW -> {
                if (profile.latestReleases.isNotEmpty()) {
                    item(key = "new_releases_title") {
                        Text(
                            text = "Синглы и новые релизы (${profile.latestReleases.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    item(key = "new_releases_carousel") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(profile.latestReleases, key = { "rel_${it.browseId}" }) { rel ->
                                MusicAlbumCarouselTile(
                                    album = rel,
                                    onClick = { onOpenAlbum(rel) },
                                )
                            }
                        }
                    }
                }

                if (profile.latestTracks.isNotEmpty()) {
                    item(key = "new_tracks_title") {
                        Text(
                            text = "Треки из новых релизов",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                        )
                    }
                    items(
                        items = profile.latestTracks,
                        key = { "new_tr_${it.id}" },
                    ) { track ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            SearchResultCard(
                                entry = track,
                                showArtist = false,
                                onPlayOnline = { onPlayTrack(track) },
                                onQuickDownload = { onProbeDownloadTrack(track) },
                                onDownload = { onProbeDownloadTrack(track) },
                                onSendToUrl = { onSendToUrl(track) },
                            )
                        }
                    }
                } else if (profile.latestReleases.isEmpty()) {
                    item(key = "empty_new") {
                        Text(
                            text = "Новых синглов или релизов пока не найдено",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }

            MusicArtistTab.ALBUMS -> {
                if (profile.albums.isEmpty() && profile.latestReleases.isEmpty()) {
                    item(key = "empty_albums") {
                        Text(
                            text = "Альбомы не найдены",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                } else {
                    items(
                        items = profile.albums,
                        key = { "alb_${it.browseId}" },
                    ) { album ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            MusicAlbumListRow(
                                album = album,
                                onClick = { onOpenAlbum(album) },
                            )
                        }
                    }

                    if (profile.latestReleases.isNotEmpty()) {
                        item(key = "alb_singles_hdr") {
                            Text(
                                text = "Синглы и EP",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        items(
                            items = profile.latestReleases,
                            key = { "sgl_${it.browseId}" },
                        ) { rel ->
                            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                                MusicAlbumListRow(
                                    album = rel,
                                    onClick = { onOpenAlbum(rel) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistStatPill(
    text: String,
    highlighted: Boolean,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        border = if (highlighted) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        } else null,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun NumberedArtistTrackRow(
    rank: Int,
    entry: SearchResultEntry,
    onPlayOnline: () -> Unit,
    onDownload: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlayOnline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "$rank",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (rank <= 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(24.dp),
            )

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (!entry.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = entry.thumbnailUrl,
                        contentDescription = entry.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(
                    entry.viewCountText,
                    if (entry.durationSeconds > 0) formatDurationSeconds(entry.durationSeconds) else "",
                ).filter { it.isNotBlank() }.joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(
                onClick = onPlayOnline,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Слушать", modifier = Modifier.size(20.dp))
            }
            IconButton(
                onClick = onDownload,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    Icons.Default.Download,
                    contentDescription = "Выбрать источник и скачать",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AlbumTracklistView(
    albumProfile: MusicAlbumProfile,
    isLoading: Boolean,
    errorText: String?,
    isStandalone: Boolean = false,
    onBackToArtist: () -> Unit,
    onRetryAlbum: () -> Unit,
    onPlayTrack: (SearchResultEntry) -> Unit,
    onProbeDownloadTrack: (SearchResultEntry) -> Unit,
    onDownloadAlbumAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = albumProfile.summary
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "alb_back") {
            TextButton(
                onClick = onBackToArtist,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (isStandalone) "Назад к поиску" else "К профилю артиста")
            }
        }

        item(key = "alb_header") {
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!summary.thumbnailUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = summary.thumbnailUrl,
                                    contentDescription = summary.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(Icons.Default.Album, contentDescription = null, modifier = Modifier.size(40.dp))
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = summary.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (summary.artist.isNotBlank()) {
                                Text(
                                    text = summary.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            val sub = listOf(summary.yearText, summary.trackCountText)
                                .filter { it.isNotBlank() }
                                .joinToString(" • ")
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (albumProfile.tracks.isNotEmpty()) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { onPlayTrack(albumProfile.tracks.first()) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Слушать", maxLines = 1)
                            }
                            Button(
                                onClick = onDownloadAlbumAll,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Скачать (${albumProfile.tracks.size})", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        if (isLoading) {
            item(key = "alb_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
        } else if (!errorText.isNullOrBlank()) {
            item(key = "alb_error") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(errorText, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onRetryAlbum, shape = MaterialTheme.shapes.small) {
                        Text("Повторить")
                    }
                }
            }
        } else {
            itemsIndexed(
                items = albumProfile.tracks,
                key = { idx, tr -> "alb_tr_${idx}_${tr.id}" },
            ) { idx, track ->
                NumberedArtistTrackRow(
                    rank = idx + 1,
                    entry = track,
                    onPlayOnline = { onPlayTrack(track) },
                    onDownload = { onProbeDownloadTrack(track) },
                )
            }
        }
    }
}

@Composable
private fun DiscographyAction(profile: MusicArtistProfile, enqueue: (List<SearchResultEntry>) -> Unit) {
    val releases = androidx.compose.runtime.remember(profile) {
        (profile.albums + profile.latestReleases).filter { it.browseId.isNotBlank() }.distinctBy { it.browseId }
    }
    if (releases.isEmpty()) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var progress by androidx.compose.runtime.remember(profile) { mutableStateOf("") }
    var running by androidx.compose.runtime.remember(profile) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pending by androidx.compose.runtime.remember(profile) { mutableStateOf<List<SearchResultEntry>>(emptyList()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OutlinedButton(onClick = {
            val current = running
            if (current != null) {
                current.cancel()
            } else {
                running = scope.launch {
                    val tracks = linkedMapOf<String, SearchResultEntry>()
                    var failed = 0
                    try {
                        for ((index, release) in releases.withIndex()) {
                            progress = "Проверяю релизы · ${index + 1} / ${releases.size}"
                            val found = try {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.pontropy.ytplayer.data.MusicDiscoveryClient.fetchAlbumProfile(release).tracks
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                              catch (_: Exception) { emptyList() }
                            if (found.isEmpty()) failed++
                            found.filter { it.url.isNotBlank() }.forEach { tracks.putIfAbsent(it.url, it) }
                            kotlinx.coroutines.delay(240)
                        }
                        progress = "Релизов ${releases.size} · треков ${tracks.size} · недоступно $failed"
                        pending = tracks.values.toList()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        progress = ""
                        throw e
                    } finally { running = null }
                }
            }
        }) { Text(if (running != null) "Отменить поиск" else "Дискография · ${releases.size} релизов") }
        if (progress.isNotBlank()) Text(progress, style = MaterialTheme.typography.bodySmall)
    }
    if (pending.isNotEmpty()) androidx.compose.material3.AlertDialog(
        onDismissRequest = { pending = emptyList() },
        title = { Text(profile.summary.name) },
        text = { Text("$progress\nСовпадающие ссылки объединены. Используется выбранный формат музыки.") },
        confirmButton = { Button(onClick = { enqueue(pending); pending = emptyList() }) { Text("В очередь") } },
        dismissButton = { TextButton(onClick = { pending = emptyList() }) { Text("Отмена") } },
    )
}
