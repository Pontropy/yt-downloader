package com.pontropy.ytplayer.ui.download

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pontropy.ytplayer.data.AppSection
import com.pontropy.ytplayer.data.AppSettings
import com.pontropy.ytplayer.data.AudioLanguages
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.MusicSourceProbeState
import com.pontropy.ytplayer.data.PendingDownloadSpec
import com.pontropy.ytplayer.data.QualityPreset
import com.pontropy.ytplayer.data.SearchResultEntry
import com.pontropy.ytplayer.data.VerifiedTrackSource
import com.pontropy.ytplayer.ui.formatDurationSeconds

/**
 * Pre-download sheet that verifies a music track across YouTube Music, SoundCloud, and Spotify/iTunes
 * in real time and lets the user preview streams, choose the source, optionally attach catalog artwork,
 * and enqueue with the format from Settings (or an optional one-off override).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MusicSourcePickerSheet(
    state: MusicSourceProbeState,
    settings: AppSettings,
    onRetryProbe: (SearchResultEntry) -> Unit,
    onPreviewSource: (SearchResultEntry) -> Unit,
    onConfirmDownload: (PendingDownloadSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    if (state is MusicSourceProbeState.Idle) return

    val anchor = when (state) {
        is MusicSourceProbeState.Loading -> state.anchor
        is MusicSourceProbeState.Loaded -> state.anchor
        MusicSourceProbeState.Idle -> return
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedCandidateUrl by remember(anchor.url) { mutableStateOf(anchor.url) }
    var useCatalogTags by remember(anchor.url) { mutableStateOf(true) }
    var chosenPreset by remember(anchor.url, settings.defaultMusicPreset) { mutableStateOf(settings.defaultMusicPreset) }
    var showFormatOverride by remember(anchor.url) { mutableStateOf(false) }

    val loaded = state as? MusicSourceProbeState.Loaded
    val candidates = loaded?.candidates.orEmpty()
    val selectedCandidate: VerifiedTrackSource? = remember(candidates, selectedCandidateUrl) {
        candidates.firstOrNull { it.entry.url == selectedCandidateUrl } ?: candidates.firstOrNull()
    }

    LaunchedEffect(candidates) {
        if (candidates.isNotEmpty() && candidates.none { it.entry.url == selectedCandidateUrl }) {
            selectedCandidateUrl = candidates.first().entry.url
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Anchor Track Header
            item(key = "probe_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val headerThumb = if (useCatalogTags) {
                        loaded?.spotifyMetadata?.thumbnailUrl ?: anchor.thumbnailUrl
                    } else {
                        anchor.thumbnailUrl
                    }
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!headerThumb.isNullOrBlank()) {
                            AsyncImage(
                                model = headerThumb,
                                contentDescription = anchor.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().height(56.dp),
                            )
                        } else {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = anchor.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = listOf(
                            anchor.artist,
                            if (anchor.durationSeconds > 0) formatDurationSeconds(anchor.durationSeconds) else "",
                        ).filter { it.isNotBlank() }.joinToString(" • ")
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            when (state) {
                is MusicSourceProbeState.Loading -> {
                    item(key = "probe_loading") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Проверяем наличие трека...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "YouTube Music · SoundCloud · обложка каталога",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                is MusicSourceProbeState.Loaded -> {
                    item(key = "probe_section_hdr") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (selectedCandidate == candidates.firstOrNull()) "Автовыбор · лучшее совпадение" else "Источник выбран вручную",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(
                                onClick = { onRetryProbe(anchor) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Перепроверить")
                            }
                        }
                    }

                    if (candidates.isEmpty()) {
                        item(key = "probe_empty") {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Не удалось найти прямой поток на YT Music или SoundCloud",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "Попробуйте перепроверить или найти трек с более точным названием и артистом.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    } else {
                        items(candidates, key = { it.entry.url }) { cand ->
                            val isSelected = selectedCandidate?.entry?.url == cand.entry.url
                            SourceCandidateCard(
                                candidate = cand,
                                selected = isSelected,
                                onSelect = { selectedCandidateUrl = cand.entry.url },
                                onPreview = { onPreviewSource(cand.entry) },
                            )
                        }
                    }

                    // Optional Catalog/Spotify Cover & Tags toggle
                    val catalogMeta = state.spotifyMetadata
                    if (catalogMeta != null) {
                        item(key = "probe_spotify_tags") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { useCatalogTags = !useCatalogTags },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Checkbox(
                                        checked = useCatalogTags,
                                        onCheckedChange = { useCatalogTags = it },
                                    )
                                    if (!catalogMeta.thumbnailUrl.isNullOrBlank()) {
                                        AsyncImage(
                                            model = catalogMeta.thumbnailUrl,
                                            contentDescription = catalogMeta.album,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(MaterialTheme.shapes.extraSmall),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Обложка и теги (Spotify / каталог)",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        val albumSub = listOf(catalogMeta.artist, catalogMeta.album)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" • ")
                                        if (albumSub.isNotBlank()) {
                                            Text(
                                                text = albumSub,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Format summary row (driven by Settings, expandable if user wants a quick override)
                    item(key = "probe_format_bar") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Формат скачивания: ${chosenPreset.shortLabel}" +
                                        if (chosenPreset == settings.defaultMusicPreset) " (из Настроек)" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = { showFormatOverride = !showFormatOverride },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(if (showFormatOverride) "Скрыть" else "Изменить")
                                    Icon(
                                        imageVector = if (showFormatOverride) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }

                            if (showFormatOverride) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    QualityPreset.musicEntries.forEach { preset ->
                                        FilterChip(
                                            selected = chosenPreset == preset,
                                            onClick = { chosenPreset = preset },
                                            label = { Text(preset.shortLabel) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Action Buttons
                    item(key = "probe_confirm_row") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = MaterialTheme.shapes.small,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.weight(0.9f),
                            ) {
                                Text("Отмена", maxLines = 1)
                            }
                            Button(
                                onClick = {
                                    val chosen = selectedCandidate ?: return@Button
                                    val meta = state.spotifyMetadata
                                    val useMeta = useCatalogTags && meta != null
                                    val finalTitle = if (useMeta && meta.title.isNotBlank()) meta.title else chosen.entry.title
                                    val finalArtist = if (useMeta && meta.artist.isNotBlank()) meta.artist else chosen.entry.artist
                                    val finalAlbum = if (useMeta && meta.album.isNotBlank()) meta.album else chosen.entry.album
                                    val finalThumb = if (useMeta) meta.thumbnailUrl ?: chosen.entry.thumbnailUrl else chosen.entry.thumbnailUrl

                                    onConfirmDownload(
                                        PendingDownloadSpec(
                                            url = chosen.entry.url,
                                            preset = chosenPreset,
                                            audioCode = AudioLanguages.ORIGINAL,
                                            title = finalTitle.ifBlank { anchor.title },
                                            artist = finalArtist.ifBlank { anchor.artist },
                                            album = finalAlbum,
                                            thumbnailUrl = finalThumb,
                                            durationSeconds = chosen.entry.durationSeconds.takeIf { it > 0 } ?: anchor.durationSeconds,
                                            section = AppSection.MUSIC,
                                            sourceLabel = chosen.platform.badge,
                                            metadataLocked = useMeta,
                                            sponsorBlock = "music_offtopic" in settings.sponsorBlockCategories,
                                        )
                                    )
                                },
                                enabled = selectedCandidate != null,
                                shape = MaterialTheme.shapes.small,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.weight(2.1f),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                val shortSource = when (selectedCandidate?.platform) {
                                    MediaPlatform.YOUTUBE_MUSIC -> "YTM"
                                    MediaPlatform.SOUNDCLOUD -> "SC"
                                    else -> selectedCandidate?.platform?.badge.orEmpty()
                                }
                                Text(
                                    text = if (shortSource.isNotBlank()) {
                                        "Скачать ($shortSource · ${chosenPreset.shortLabel})"
                                    } else {
                                        "Скачать (${chosenPreset.shortLabel})"
                                    },
                                    maxLines = 1,
                                    softWrap = false,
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
private fun SourceCandidateCard(
    candidate: VerifiedTrackSource,
    selected: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
) {
    val isSoundCloud = candidate.platform == MediaPlatform.SOUNDCLOUD
    val badgeColor = if (isSoundCloud) {
        Color(0xFFFF6D00).copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
    }
    val badgeTextColor = if (isSoundCloud) {
        Color(0xFFFF9100)
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = badgeColor,
                    ) {
                        Text(
                            text = candidate.platform.badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeTextColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (candidate.entry.durationSeconds > 0) {
                        Text(
                            text = formatDurationSeconds(candidate.entry.durationSeconds),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (candidate.entry.viewCountText.isNotBlank()) {
                        Text(
                            text = "• ${candidate.entry.viewCountText}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Text(
                    text = candidate.entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val sub = listOf(candidate.entry.artist, candidate.qualityBadge)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(
                onClick = onPreview,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "Предпрослушать",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
