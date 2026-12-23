package com.pontropy.ytplayer.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pontropy.ytplayer.data.AppSection
import com.pontropy.ytplayer.data.ChannelProfileUiState
import com.pontropy.ytplayer.data.ChannelSearchEntry
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.MusicAlbumSummary
import com.pontropy.ytplayer.data.MusicArtistSummary
import com.pontropy.ytplayer.data.MusicArtistUiState
import com.pontropy.ytplayer.data.OnlineTrackBookmark
import com.pontropy.ytplayer.data.SearchResultEntry
import com.pontropy.ytplayer.data.SearchSource
import com.pontropy.ytplayer.data.SearchUiState
import com.pontropy.ytplayer.data.StreamResolveState
import com.pontropy.ytplayer.data.SubscribedChannel
import com.pontropy.ytplayer.ui.formatDurationSeconds

@Composable
fun SearchTabScreen(
    activeSection: AppSection,
    query: String,
    source: SearchSource,
    isHistoryOpen: Boolean,
    wasFieldFocused: Boolean,
    searchState: SearchUiState,
    channelProfileState: ChannelProfileUiState,
    musicArtistState: MusicArtistUiState,
    streamResolveState: StreamResolveState,
    recentQueries: List<String>,
    customPresets: List<String>,
    subscribedChannels: List<SubscribedChannel>,
    isCheckingSubscriptions: Boolean,
    onSourceSelected: (SearchSource) -> Unit,
    onSearch: (query: String, source: SearchSource) -> Unit,
    onDismissHistory: () -> Unit,
    onProbeDownloadMusic: (SearchResultEntry) -> Unit,
    onDownloadAllCollection: (List<SearchResultEntry>) -> Unit,
    onLoadSubscriptionsFeed: () -> Unit,
    onCheckSubscriptionsNow: () -> Unit,
    onOpenChannel: (ChannelSearchEntry) -> Unit,
    onCloseChannel: () -> Unit,
    onLoadPopularVideos: () -> Unit,
    onToggleSubscribeChannel: (SubscribedChannel) -> Unit,
    onToggleChannelAutoDownload: (String, Boolean) -> Unit,
    onOpenMusicArtist: (MusicArtistSummary) -> Unit,
    onOpenMusicAlbum: (MusicAlbumSummary) -> Unit,
    onCloseMusicAlbum: () -> Unit,
    onPlayOnline: (SearchResultEntry) -> Unit,
    onDismissStreamResolve: () -> Unit,
    onRemoveRecentQuery: (String) -> Unit,
    onClearRecentQueries: () -> Unit,
    onSaveCustomPresets: (List<String>) -> Unit,
    onResetCustomPresets: () -> Unit,
    onPickToDownload: (SearchResultEntry) -> Unit,
    onCopyToUrlField: (SearchResultEntry) -> Unit,
    onClearSearch: () -> Unit = {},
    onLaunchPotok: ((String) -> Unit)? = null,
    isPotokLoading: Boolean = false,
    onlineBookmarks: List<OnlineTrackBookmark> = emptyList(),
    onToggleOnlineFavorite: ((SearchResultEntry) -> Unit)? = null,
    onAddOnlineToPlaylist: ((SearchResultEntry) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val resultsListState = rememberLazyListState()
    var showPresetsEditor by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {

        if (channelProfileState !is ChannelProfileUiState.Closed) {
            ChannelProfileScreen(
                state = channelProfileState,
                subscribedChannels = subscribedChannels,
                onBack = onCloseChannel,
                onRetryOpen = onOpenChannel,
                onLoadPopular = onLoadPopularVideos,
                onToggleSubscribe = onToggleSubscribeChannel,
                onToggleAutoDownload = onToggleChannelAutoDownload,
                onPlayOnline = onPlayOnline,
                onPickToDownload = onPickToDownload,
                onCopyToUrlField = onCopyToUrlField,
                modifier = Modifier.weight(1f),
            )
            return
        }

        if (musicArtistState !is MusicArtistUiState.Closed) {
            MusicArtistProfileScreen(
                state = musicArtistState,
                onRetryArtist = onOpenMusicArtist,
                onCloseAlbum = onCloseMusicAlbum,
                onOpenAlbum = onOpenMusicAlbum,
                onPlayTrack = onPlayOnline,
                onProbeDownloadTrack = onProbeDownloadMusic,
                onDownloadBatchTracks = onDownloadAllCollection,
                onSendToUrl = onCopyToUrlField,
                modifier = Modifier.weight(1f),
            )
            return
        }

        val matchingHistory = remember(recentQueries, query) {
            val q = query.trim()
            if (q.isBlank()) recentQueries
            else {
                val filtered = recentQueries.filter { it.contains(q, ignoreCase = true) }
                filtered.ifEmpty { recentQueries }
            }
        }

        fun dismissSearchChrome() {
            onDismissHistory()
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }

        fun submitSearch(targetQuery: String = query, targetSource: SearchSource = source) {
            val cleaned = targetQuery.trim()
            if (cleaned.isNotBlank()) {
                dismissSearchChrome()
                onSearch(cleaned, targetSource)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Sliding search history tray triggered by the TopAppBar search field
            AnimatedVisibility(
                visible = isHistoryOpen && matchingHistory.isNotEmpty(),
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "История запросов",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = {
                                    onClearRecentQueries()
                                    onDismissHistory()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Очистить", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        HorizontalDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                        ) {
                            matchingHistory.take(6).forEach { histItem ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { submitSearch(histItem, source) }
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = histItem,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { onRemoveRecentQuery(histItem) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Удалить из истории",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Single slim filter strip (Music: Всё / Треки / Артисты / Альбомы; Video: YouTube / Авторы / Подписки)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(SearchSource.forSection(activeSection), key = { it.name }) { item ->
                    FilterChip(
                        selected = source == item,
                        onClick = {
                            onSourceSelected(item)
                            if (item == SearchSource.SUBSCRIPTIONS) {
                                dismissSearchChrome()
                                onLoadSubscriptionsFeed()
                            } else if (query.isNotBlank()) {
                                submitSearch(query, item)
                            } else if (source == SearchSource.SUBSCRIPTIONS) {
                                onClearSearch()
                            }
                        },
                        shape = MaterialTheme.shapes.small,
                        leadingIcon = if (activeSection == AppSection.VIDEO) {
                            {
                                Icon(
                                    imageVector = when (item) {
                                        SearchSource.YOUTUBE -> Icons.Default.PlayArrow
                                        SearchSource.AUTHORS -> Icons.Default.Person
                                        SearchSource.SUBSCRIPTIONS -> Icons.Default.Bookmarks
                                        else -> Icons.Default.Search
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else null,
                        label = {
                            Text(
                                text = item.label,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                    )
                }
                if (source == SearchSource.SUBSCRIPTIONS) {
                    item(key = "subs_refresh_chip") {
                        FilledTonalIconButton(
                            onClick = {
                                dismissSearchChrome()
                                onLoadSubscriptionsFeed()
                            },
                            enabled = searchState !is SearchUiState.Loading,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Обновить подписки",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            // User-customizable quick queries row with edit icon pinned on the far right
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (customPresets.isEmpty()) {
                        item {
                            FilterChip(
                                selected = false,
                                onClick = {
                                    dismissSearchChrome()
                                    showPresetsEditor = true
                                },
                                shape = MaterialTheme.shapes.small,
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                label = { Text("Добавить свои запросы") },
                            )
                        }
                    } else {
                        items(customPresets, key = { it }) { preset ->
                            FilterChip(
                                selected = query.trim().equals(preset, ignoreCase = true),
                                onClick = { submitSearch(preset, source) },
                                shape = MaterialTheme.shapes.small,
                                label = {
                                    Text(
                                        text = preset,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }

                FilledTonalIconButton(
                    onClick = {
                        dismissSearchChrome()
                        showPresetsEditor = true
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "Настроить быстрые запросы",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        when (searchState) {
            is SearchUiState.Idle -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .clickable(
                            interactionSource = null,
                            indication = null,
                        ) {
                            dismissSearchChrome()
                        }
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            if (activeSection == AppSection.MUSIC) Icons.Default.MusicNote else Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                        )
                        Text(
                            if (activeSection == AppSection.MUSIC) {
                                "Музыка: YT Music, SoundCloud и Spotify"
                            } else {
                                "Поиск видео и авторов на YouTube"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (activeSection == AppSection.MUSIC) {
                                "Найдите трек или вставьте ссылку на трек/альбом/плейлист Spotify, SoundCloud или YT Music — слушайте онлайн или сразу сохраняйте в медиатеку."
                            } else {
                                "Найдите видео или автора, нажмите на превью для просмотра онлайн или подпишитесь на канал."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (activeSection == AppSection.MUSIC && onLaunchPotok != null) {
                            Spacer(Modifier.height(6.dp))
                            var selectedMood by remember { mutableStateOf("") }
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Waves,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(
                                            "Поток",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Surface(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = MaterialTheme.shapes.extraSmall,
                                        ) {
                                            Text(
                                                "BETA",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        "Бесконечный музыкальный микс по вашей медиатеке и настроению.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val moods = listOf(
                                        "" to "Микс",
                                        "focus" to "Фокус",
                                        "energy" to "Энергия",
                                        "chill" to "Спокойно",
                                        "hits" to "Новинки",
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(moods) { (code, label) ->
                                            FilterChip(
                                                selected = selectedMood == code,
                                                onClick = { selectedMood = code },
                                                label = { Text(label) },
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = { onLaunchPotok(selectedMood) },
                                        enabled = !isPotokLoading,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        if (isPotokLoading) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text("Подбор Потока...")
                                        } else {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Включить Поток (Beta)")
                                        }
                                    }
                                }
                            }
                        }
                        if (activeSection == AppSection.VIDEO && subscribedChannels.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Мои подписки",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) {
                                items(subscribedChannels, key = { it.channelId }) { sub ->
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            dismissSearchChrome()
                                            onOpenChannel(sub.toSearchEntry())
                                        },
                                        shape = MaterialTheme.shapes.small,
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Person,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        label = { Text(sub.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            is SearchUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = when (searchState.source) {
                                SearchSource.AUTHORS -> "Ищем авторов «${searchState.query}»..."
                                SearchSource.SUBSCRIPTIONS -> "Обновляем ленту подписок..."
                                SearchSource.MUSIC_ARTISTS -> "Ищем артистов и статистику «${searchState.query}»..."
                                SearchSource.MUSIC_ALBUMS -> "Ищем альбомы «${searchState.query}»..."
                                else -> "Ищем «${searchState.query}»..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is SearchUiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = searchState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(
                            onClick = { submitSearch(searchState.query, searchState.source) },
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text("Повторить")
                        }
                    }
                }
            }

            is SearchUiState.Loaded -> {
                LaunchedEffect(resultsListState.isScrollInProgress) {
                    if (resultsListState.isScrollInProgress && (isHistoryOpen || wasFieldFocused)) {
                        dismissSearchChrome()
                    }
                }
                val subscribedIds = remember(subscribedChannels) {
                    subscribedChannels.map { it.channelId }.toSet()
                }
                if (searchState.source == SearchSource.SUBSCRIPTIONS && subscribedChannels.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Default.Bookmarks,
                                contentDescription = null,
                                modifier = Modifier.size(44.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                            )
                            Text(
                                "Подписок пока нет",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Найдите автора в вкладке «Авторы» или через YouTube и нажмите «Подписаться».",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = {
                                    onClearSearch()
                                    onSourceSelected(SearchSource.AUTHORS)
                                },
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text("Найти авторов")
                            }
                        }
                    }
                } else {
                    val visibleChannels = remember(searchState.source, searchState.channels) {
                        when (searchState.source) {
                            SearchSource.AUTHORS -> searchState.channels
                            SearchSource.SUBSCRIPTIONS -> emptyList()
                            else -> searchState.channels.take(1)
                        }
                    }
                    LazyColumn(
                        state = resultsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (searchState.source == SearchSource.SUBSCRIPTIONS) {
                            item(key = "subs_strip") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    LazyRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        items(searchState.channels, key = { "sub_${it.channelId}" }) { ch ->
                                            FilterChip(
                                                selected = false,
                                                onClick = { onOpenChannel(ch) },
                                                shape = MaterialTheme.shapes.small,
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.Person,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                },
                                                label = {
                                                    Text(
                                                        ch.title,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                    FilledTonalIconButton(
                                        onClick = onCheckSubscriptionsNow,
                                        enabled = !isCheckingSubscriptions,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        if (isCheckingSubscriptions) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Icon(
                                                Icons.Default.Refresh,
                                                contentDescription = "Проверить новинки",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        items(
                            items = visibleChannels,
                            key = { "channel_${it.channelId}" },
                        ) { channel ->
                            AuthorProfileHeaderCard(
                                channel = channel,
                                isSubscribed = channel.channelId in subscribedIds,
                                onToggleSubscribe = {
                                    onToggleSubscribeChannel(
                                        SubscribedChannel(
                                            channelId = channel.channelId,
                                            title = channel.title,
                                            handle = channel.handle,
                                            subscriberCountText = channel.subscriberCountText,
                                            avatarUrl = channel.avatarUrl,
                                            bannerUrl = channel.bannerUrl,
                                            isVerified = channel.isVerified,
                                        )
                                    )
                                },
                                onClick = {
                                    dismissSearchChrome()
                                    onOpenChannel(channel)
                                },
                            )
                        }
                        if (searchState.collectionTitle != null && searchState.results.isNotEmpty()) {
                            item(key = "spotify_col_banner") {
                                Card(
                                    shape = MaterialTheme.shapes.medium,
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (!searchState.collectionCoverUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = searchState.collectionCoverUrl,
                                                contentDescription = searchState.collectionTitle,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(56.dp)
                                                    .clip(MaterialTheme.shapes.small),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = searchState.collectionTitle,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = buildList {
                                                    if (!searchState.collectionSubtitle.isNullOrBlank()) add(searchState.collectionSubtitle)
                                                    add("Треков: ${searchState.results.size}")
                                                }.joinToString(" • "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Button(
                                            onClick = { onDownloadAllCollection(searchState.results) },
                                            shape = MaterialTheme.shapes.small,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Всё (${searchState.results.size})")
                                        }
                                    }
                                }
                            }
                        }
                        if (searchState.artists.isNotEmpty()) {
                            items(
                                items = searchState.artists,
                                key = { "music_artist_${it.id}" },
                            ) { artist ->
                                MusicArtistHeaderCard(
                                    artist = artist,
                                    onClick = {
                                        dismissSearchChrome()
                                        onOpenMusicArtist(artist)
                                    },
                                )
                            }
                        }

                        if (searchState.albums.isNotEmpty()) {
                            if (searchState.source == SearchSource.MUSIC_ALBUMS) {
                                items(
                                    items = searchState.albums,
                                    key = { "music_album_row_${it.browseId}" },
                                ) { album ->
                                    MusicAlbumListRow(
                                        album = album,
                                        onClick = {
                                            dismissSearchChrome()
                                            onOpenMusicAlbum(album)
                                        },
                                    )
                                }
                            } else {
                                item(key = "music_albums_carousel_hdr") {
                                    Text(
                                        text = "Альбомы и релизы",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                item(key = "music_albums_carousel") {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        items(searchState.albums, key = { "alb_tile_${it.browseId}" }) { album ->
                                            MusicAlbumCarouselTile(
                                                album = album,
                                                onClick = {
                                                    dismissSearchChrome()
                                                    onOpenMusicAlbum(album)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        itemsIndexed(searchState.results, key = { idx, it -> "${idx}_${it.id}_${it.url}" }) { _, entry ->
                            val isBookmarkedFav = onlineBookmarks.any { (it.id == entry.id || it.url == entry.url) && it.isFavorite }
                            SearchResultCard(
                                entry = entry,
                                onPlayOnline = {
                                    dismissSearchChrome()
                                    onPlayOnline(entry)
                                },
                                onQuickDownload = if (activeSection == AppSection.MUSIC || entry.isMusic) {
                                    {
                                        dismissSearchChrome()
                                        onProbeDownloadMusic(entry)
                                    }
                                } else null,
                                onDownload = {
                                    dismissSearchChrome()
                                    if (activeSection == AppSection.MUSIC || entry.isMusic) {
                                        onProbeDownloadMusic(entry)
                                    } else {
                                        onPickToDownload(entry)
                                    }
                                },
                                onSendToUrl = {
                                    dismissSearchChrome()
                                    onCopyToUrlField(entry)
                                },
                                isOnlineFavorite = isBookmarkedFav,
                                onToggleFavorite = if (entry.isMusic && onToggleOnlineFavorite != null) {
                                    { onToggleOnlineFavorite(entry) }
                                } else null,
                                onAddToPlaylist = if (entry.isMusic && onAddOnlineToPlaylist != null) {
                                    { onAddOnlineToPlaylist(entry) }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showPresetsEditor) {
        CustomSearchPresetsDialog(
            initialPresets = customPresets,
            onDismiss = { showPresetsEditor = false },
            onSave = { updated ->
                onSaveCustomPresets(updated)
                showPresetsEditor = false
            },
            onReset = {
                onResetCustomPresets()
                showPresetsEditor = false
            },
        )
    }
}

@Composable
private fun CustomSearchPresetsDialog(
    initialPresets: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
    onReset: () -> Unit,
) {
    val editable = remember(initialPresets) {
        mutableStateListOf<String>().apply { addAll(initialPresets) }
    }
    var newPresetInput by remember { mutableStateOf("") }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var editingValue by remember { mutableStateOf("") }

    fun commitInlineEdit() {
        val idx = editingIndex ?: return
        val cleaned = editingValue.trim()
        if (idx in editable.indices && cleaned.isNotBlank()) {
            editable[idx] = cleaned
        }
        editingIndex = null
        editingValue = ""
    }

    fun addNew() {
        val cleaned = newPresetInput.trim()
        if (cleaned.isNotBlank() && editable.none { it.equals(cleaned, ignoreCase = true) }) {
            editable.add(cleaned)
            newPresetInput = ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        title = { Text("Быстрые запросы") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newPresetInput,
                        onValueChange = { newPresetInput = it },
                        modifier = Modifier.weight(1f),
                        shape = MaterialTheme.shapes.small,
                        singleLine = true,
                        placeholder = { Text("Новый запрос...") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addNew() }),
                    )
                    FilledTonalIconButton(
                        onClick = { addNew() },
                        enabled = newPresetInput.isNotBlank(),
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Добавить")
                    }
                }

                if (editable.isEmpty()) {
                    Text(
                        text = "Список пуст. Добавьте свои теги поиска или сбросьте стандартные.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(editable) { index, item ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (editingIndex == index) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        OutlinedTextField(
                                            value = editingValue,
                                            onValueChange = { editingValue = it },
                                            modifier = Modifier.weight(1f),
                                            shape = MaterialTheme.shapes.small,
                                            singleLine = true,
                                        )
                                        IconButton(
                                            onClick = {
                                                val clean = editingValue.trim()
                                                if (clean.isNotBlank()) {
                                                    editable[index] = clean
                                                }
                                                editingIndex = null
                                            },
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "Сохранить изменение",
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = item,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (index > 0) {
                                            IconButton(
                                                onClick = {
                                                    commitInlineEdit()
                                                    val tmp = editable[index - 1]
                                                    editable[index - 1] = editable[index]
                                                    editable[index] = tmp
                                                },
                                                modifier = Modifier.size(30.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.ArrowUpward,
                                                    contentDescription = "Выше",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                        if (index < editable.lastIndex) {
                                            IconButton(
                                                onClick = {
                                                    commitInlineEdit()
                                                    val tmp = editable[index + 1]
                                                    editable[index + 1] = editable[index]
                                                    editable[index] = tmp
                                                },
                                                modifier = Modifier.size(30.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.ArrowDownward,
                                                    contentDescription = "Ниже",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                editingIndex = index
                                                editingValue = item
                                            },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "Редактировать",
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                commitInlineEdit()
                                                editable.removeAt(index)
                                            },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = "Удалить",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onReset, shape = MaterialTheme.shapes.small) {
                Text("По умолчанию")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    commitInlineEdit()
                    onSave(editable.toList())
                },
                shape = MaterialTheme.shapes.small,
            ) {
                Text("Сохранить")
            }
        },
    )
}

@Composable
internal fun SearchResultCard(
    entry: SearchResultEntry,
    onDownload: () -> Unit,
    onSendToUrl: () -> Unit,
    onPlayOnline: (() -> Unit)? = null,
    onQuickDownload: (() -> Unit)? = null,
    showArtist: Boolean = true,
    isOnlineFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = if (entry.isMusic && onPlayOnline != null) onPlayOnline else onDownload),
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
                    .width(if (entry.isMusic) 64.dp else 112.dp)
                    .height(64.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(enabled = onPlayOnline != null) { onPlayOnline?.invoke() },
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
                        imageVector = if (entry.isMusic) Icons.Default.MusicNote else Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                if (onPlayOnline != null) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.54f),
                        shape = CircleShape,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Смотреть / слушать онлайн",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (entry.durationSeconds > 0 || entry.publishedAgo == "В эфире") {
                    Surface(
                        color = if (entry.publishedAgo == "В эфире") {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.88f)
                        } else {
                            Color.Black.copy(alpha = 0.74f)
                        },
                        shape = MaterialTheme.shapes.extraSmall,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp),
                    ) {
                        Text(
                            text = if (entry.publishedAgo == "В эфире") {
                                "LIVE"
                            } else {
                                formatDurationSeconds(entry.durationSeconds)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    if (showArtist && entry.artist.isNotBlank()) add(entry.artist)
                    if (entry.album.isNotBlank() &&
                        entry.album != entry.title &&
                        entry.album != entry.source.label &&
                        entry.album != entry.source.badge
                    ) {
                        add(entry.album)
                    }
                    if (entry.viewCountText.isNotBlank() && entry.viewCountText != entry.source.badge) {
                        add(entry.viewCountText)
                    }
                    if (entry.publishedAgo.isNotBlank() && entry.publishedAgo != entry.source.badge) {
                        add(entry.publishedAgo)
                    }
                }.joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.isMusic) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = entry.source.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (onToggleFavorite != null) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = if (isOnlineFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = "В избранное",
                            tint = if (isOnlineFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onQuickDownload ?: onDownload,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = if (onQuickDownload != null) "Скачать сразу" else "Выбрать формат и скачать",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                if (onAddToPlaylist != null) {
                    IconButton(
                        onClick = onAddToPlaylist,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Default.PlaylistAdd,
                            contentDescription = "В плейлист",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onSendToUrl,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Default.Link,
                        contentDescription = "Вставить ссылку в Загрузку",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun StreamResolveBanner(
    streamResolveState: StreamResolveState,
    onDismiss: () -> Unit,
) {
    when (streamResolveState) {
        StreamResolveState.Idle -> Unit
        is StreamResolveState.Loading -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Подключаем онлайн-поток: ${streamResolveState.entry.title}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Отмена", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        is StreamResolveState.Error -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = streamResolveState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) {
                        Text("Закрыть")
                    }
                }
            }
        }
    }
}
