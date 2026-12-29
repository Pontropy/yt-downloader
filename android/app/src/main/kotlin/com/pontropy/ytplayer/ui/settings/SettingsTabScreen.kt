package com.pontropy.ytplayer.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pontropy.ytplayer.data.SmartLists
import com.pontropy.ytplayer.data.AppSettings
import com.pontropy.ytplayer.data.AppThemeMode
import com.pontropy.ytplayer.data.AppUpdateUiState
import com.pontropy.ytplayer.data.AudioLanguages
import com.pontropy.ytplayer.data.QualityPreset
import com.pontropy.ytplayer.data.ReleaseUpdateInfo
import com.pontropy.ytplayer.data.SubscriptionCheckSummary
import com.pontropy.ytplayer.ui.formatFileSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.io.File

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTabScreen(
    settings: AppSettings,
    appVersion: String,
    isDemoBuild: Boolean,
    updateState: AppUpdateUiState,
    isCheckingSubscriptions: Boolean,
    onCheckAppUpdate: () -> Unit,
    onDownloadAppUpdate: (ReleaseUpdateInfo) -> Unit,
    onInstallAppUpdate: (File, ReleaseUpdateInfo) -> Unit,
    onVideoAudioSelected: (String) -> Unit,
    onDefaultVideoPresetSelected: (QualityPreset) -> Unit,
    onDefaultMusicPresetSelected: (QualityPreset) -> Unit,
    onConcurrencySelected: (Int) -> Unit,
    onSubtitlesToggle: (Boolean) -> Unit,
    onSponsorBlockToggle: (Boolean) -> Unit,
    onAutoCheckSubsToggle: (Boolean) -> Unit,
    onAutoCheckIntervalSelected: (Int) -> Unit,
    onAutoCheckWifiToggle: (Boolean) -> Unit,
    onAutoDownloadSubsToggle: (Boolean) -> Unit,
    onCheckSubscriptionsNow: suspend () -> Result<SubscriptionCheckSummary>,
    onPickVideoFolder: () -> Unit,
    onResetVideoFolder: () -> Unit,
    onPickMusicFolder: () -> Unit,
    onResetMusicFolder: () -> Unit,
    onThemeSelected: (AppThemeMode) -> Unit,
    onExportToggle: (Boolean) -> Unit,
    onPickCookiesFile: () -> Unit,
    onClearCookiesFile: () -> Unit,
    onUpdateYtDlp: suspend () -> Result<String>,
    onSkipDuplicatesToggle: (Boolean) -> Unit = {},
    onAutoFetchLyricsToggle: (Boolean) -> Unit = {},
    onCrossfadeChanged: (Int) -> Unit = {},
    onAutoMixWaveToggle: (Boolean) -> Unit = {},
    onSmartFoldersToggle: (Boolean) -> Unit = {},
    onReorganizeMusicLibrary: () -> Unit = {},
    reorgState: com.pontropy.ytplayer.ReorgUiState = com.pontropy.ytplayer.ReorgUiState(),
    onClipboardPromptToggle: (Boolean) -> Unit = {},
    onAutoCheckAppUpdatesToggle: (Boolean) -> Unit = {},
    onExportProfileJson: () -> Unit = {},
    onImportProfileJson: () -> Unit = {},
    onOpenLanSync: () -> Unit = {},
    onNormalizeVolumeToggle: (Boolean) -> Unit = {},
    onSponsorBlockCategoriesChanged: (List<String>) -> Unit = {},
    onEmbedChaptersToggle: (Boolean) -> Unit = {},
    onSplitChaptersToggle: (Boolean) -> Unit = {},
    onPoTokenChanged: (String) -> Unit = {},
    onWidgetThemeSelected: (String) -> Unit = {},
    onOpenYouTubeWebLogin: () -> Unit = {},
    onTestNetworkConnection: suspend () -> Result<String> = { Result.success("OK") },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var isUpdating by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var subCheckMessage by remember { mutableStateOf<String?>(null) }
    var netBusy by remember { mutableStateOf(false) }
    var crossfadeDraft by remember(settings.crossfadeSeconds) {
        mutableIntStateOf(settings.crossfadeSeconds)
    }
    var poDraft by rememberSaveable { mutableStateOf(settings.poToken) }
    var lastCommittedPo by rememberSaveable { mutableStateOf(settings.poToken) }
    LaunchedEffect(settings.poToken) {
        if (settings.poToken != lastCommittedPo && poDraft.trim() == lastCommittedPo) {
            poDraft = settings.poToken
            lastCommittedPo = settings.poToken
        }
    }
    LaunchedEffect(poDraft, settings.poToken) {
        val trimmed = poDraft.trim()
        if (trimmed != settings.poToken) {
            delay(400L)
            if (poDraft.trim() == trimmed) {
                lastCommittedPo = trimmed
                onPoTokenChanged(trimmed)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            val trimmed = poDraft.trim()
            if (trimmed != lastCommittedPo) {
                lastCommittedPo = trimmed
                onPoTokenChanged(trimmed)
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Video Settings
        item {
            SectionCard(title = "Видео (YouTube)") {
                Text(
                    "Качество и формат по умолчанию (.mp4)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QualityPreset.videoEntries.forEach { preset ->
                        FilterChip(
                            selected = settings.defaultVideoPreset == preset,
                            onClick = { onDefaultVideoPresetSelected(preset) },
                            label = { Text(preset.shortLabel) },
                        )
                    }
                }
                Text(
                    text = "Выбрано: ${settings.defaultVideoPreset.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )

                Spacer(Modifier.height(10.dp))
                Text(
                    "Язык аудиодорожки для видео",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioLanguages.commonCodes.forEach { code ->
                        FilterChip(
                            selected = settings.videoAudioCode == code,
                            onClick = { onVideoAudioSelected(code) },
                            label = { Text(AudioLanguages.formatLabel(code)) },
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Автозагрузка субтитров (.srt)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.downloadSubtitles, onCheckedChange = onSubtitlesToggle)
                }

                Spacer(Modifier.height(8.dp))
                FolderPickerRow(
                    label = if (settings.videoTreeUri != null) "Папка видео: выбрана своя папка" else "Папка видео: Movies/YT Downloader",
                    hasCustom = settings.videoTreeUri != null,
                    onPick = onPickVideoFolder,
                    onReset = onResetVideoFolder,
                )
            }
        }

        // 2. Music Settings
        item {
            SectionCard(title = "Музыка (YT Music / SoundCloud / Spotify)") {
                Text(
                    "Формат и качество по умолчанию",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QualityPreset.musicEntries.forEach { preset ->
                        FilterChip(
                            selected = settings.defaultMusicPreset == preset,
                            onClick = { onDefaultMusicPresetSelected(preset) },
                            label = { Text(preset.shortLabel) },
                        )
                    }
                }
                Text(
                    text = "Выбранный формат: ${settings.defaultMusicPreset.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Автозагрузка текстов (.lrc)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Синхронизированные тексты песен через LRCLIB",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.autoFetchLyrics, onCheckedChange = onAutoFetchLyricsToggle)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Авто-Поток (Beta)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Подбирать похожие треки после конца очереди",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.autoMixWave, onCheckedChange = onAutoMixWaveToggle)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Нормализация громкости", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Выравнивать тихие треки в плеере",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.normalizeVolume, onCheckedChange = onNormalizeVolumeToggle)
                }

                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (crossfadeDraft > 0) "Кроссфейд: $crossfadeDraft сек" else "Кроссфейд: Выкл",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Slider(
                        value = crossfadeDraft.toFloat(),
                        onValueChange = { crossfadeDraft = it.roundToInt().coerceIn(0, 8) },
                        onValueChangeFinished = { onCrossfadeChanged(crossfadeDraft) },
                        valueRange = 0f..8f,
                        steps = 7,
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Умные папки (Артист / Альбом)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Сортировать скачанную музыку по подпапкам",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.smartMusicFolders, onCheckedChange = onSmartFoldersToggle)
                }

                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        if (!reorgState.busy) {
                            onReorganizeMusicLibrary()
                        }
                    },
                    enabled = !reorgState.busy,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (reorgState.busy) "Сортировка..." else "✨ Рассортировать медиатеку по Артист/Альбом")
                }
                reorgState.statusMsg?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                reorgState.errorMsg?.let { errText ->
                    Text(
                        text = errText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                Spacer(Modifier.height(10.dp))
                FolderPickerRow(
                    label = if (settings.musicTreeUri != null) "Папка музыки: выбрана своя папка" else "Папка музыки: Music/YT Downloader",
                    hasCustom = settings.musicTreeUri != null,
                    onPick = onPickMusicFolder,
                    onReset = onResetMusicFolder,
                )
            }
        }

        // 3. Queue & Concurrency
        item {
            SectionCard(title = "Очередь и скачивание") {
                Text(
                    "Доступные форматы видео и музыки определяются автоматически для каждой ссылки перед загрузкой.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(10.dp))
                Text(
                    "Одновременных загрузок: ${settings.maxConcurrentDownloads}",
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3).forEach { count ->
                        FilterChip(
                            selected = settings.maxConcurrentDownloads == count,
                            onClick = { onConcurrencySelected(count) },
                            label = { Text("$count поток${if (count > 1) "а" else ""}") },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SponsorBlock: вырезать рекламу",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Автоудаление рекламных интеграций через yt-dlp при скачивании",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.sponsorBlockEnabled,
                        onCheckedChange = onSponsorBlockToggle,
                    )
                }

                if (settings.sponsorBlockEnabled) {
                    val categories = listOf(
                        "sponsor" to "Реклама",
                        "selfpromo" to "Самопромо",
                        "interaction" to "Лайки/Подписки",
                        "intro" to "Интро",
                        "outro" to "Аутро",
                        "music_offtopic" to "Вне музыки",
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        categories.forEach { (id, lbl) ->
                            val selected = id in settings.sponsorBlockCategories
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) {
                                        settings.sponsorBlockCategories - id
                                    } else {
                                        settings.sponsorBlockCategories + id
                                    }
                                    onSponsorBlockCategoriesChanged(next)
                                },
                                label = { Text(lbl) },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Вшивать главы (Chapters)", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Добавлять оглавление с YouTube внутрь файла",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.embedChapters, onCheckedChange = onEmbedChaptersToggle)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Разрезать по главам", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Сохранять главы отдельными файлами (--split-chapters)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.splitChapters, onCheckedChange = onSplitChaptersToggle)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Пропускать уже скачанные",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Защита от дубликатов по истории и URL трека/видео",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.skipDuplicates,
                        onCheckedChange = onSkipDuplicatesToggle,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ссылки из буфера обмена",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Предлагать быстрое скачивание при возврате в приложение",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.clipboardQuickPrompt,
                        onCheckedChange = onClipboardPromptToggle,
                    )
                }
            }
        }

        // 3.5 Scheduled Subscription Sync (WorkManager)
        item {
            SectionCard(title = "Подписки и расписание") {
                Text(
                    text = "Отслеживаемых каналов: ${settings.subscribedChannels.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Проверять новые видео по расписанию",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Фоновая проверка через WorkManager и уведомления о новинках",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.autoCheckSubscriptions,
                        onCheckedChange = onAutoCheckSubsToggle,
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Интервал проверки",
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(12, 24).forEach { hours ->
                        FilterChip(
                            selected = settings.autoCheckIntervalHours == hours,
                            onClick = { onAutoCheckIntervalSelected(hours) },
                            label = { Text("Раз в $hours ч") },
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Проверять только по Wi-Fi", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.autoCheckWifiOnly,
                        onCheckedChange = onAutoCheckWifiToggle,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Автоскачивание свежих выпусков",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "Автоматически ставить новые ролики подписок в очередь (1080p)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.autoDownloadSubscriptions,
                        onCheckedChange = onAutoDownloadSubsToggle,
                    )
                }

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        if (!isCheckingSubscriptions) {
                            subCheckMessage = null
                            scope.launch {
                                val res = onCheckSubscriptionsNow()
                                subCheckMessage = res.fold(
                                    onSuccess = { s ->
                                        when {
                                            s.checkedChannels == 0 && s.failedChannels > 0 ->
                                                "Не удалось проверить подписки (ошибок: ${s.failedChannels}) — проверьте сеть"
                                            s.checkedChannels == 0 -> "Нет подписок — подпишитесь на автора в «Поиске»"
                                            s.newVideosCount == 0 && s.failedChannels > 0 ->
                                                "Проверено каналов: ${s.checkedChannels} (ошибок: ${s.failedChannels}) • новых видео нет"
                                            s.newVideosCount == 0 -> "Проверено каналов: ${s.checkedChannels} • новых видео нет"
                                            else -> "Найдено новинок: ${s.newVideosCount} (${s.channelNames.joinToString(", ")})"
                                        }
                                    },
                                    onFailure = { "Ошибка проверки: ${it.message}" },
                                )
                            }
                        }
                    },
                    enabled = !isCheckingSubscriptions,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isCheckingSubscriptions) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Проверяем подписки...")
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Проверить подписки сейчас")
                    }
                }

                subCheckMessage?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 4. Themes Selector
        item {
            SectionCard(title = "Тема оформления") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(AppThemeMode.entries) { mode ->
                        ThemePreviewCard(
                            mode = mode,
                            selected = settings.themeMode == mode,
                            onClick = { onThemeSelected(mode) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Стиль виджета рабочего стола", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.widgetTheme != "light",
                        onClick = { onWidgetThemeSelected("dark") },
                        label = { Text("Тёмный (Nothing)") },
                    )
                    FilterChip(
                        selected = settings.widgetTheme == "light",
                        onClick = { onWidgetThemeSelected("light") },
                        label = { Text("Светлый") },
                    )
                }
            }
        }

        // 5. Storage & yt-dlp Update
        item {
            SectionCard(title = "Хранение и движок yt-dlp") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Копировать в Галерею / Музыку",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Movies/YT Downloader и Music/YT Downloader (если не выбрана своя папка)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.exportToPublicDownloads,
                        onCheckedChange = onExportToggle,
                    )
                }

                Spacer(Modifier.height(8.dp))

                FolderPickerRow(
                    label = if (settings.hasCookiesFile) "Cookies: аккаунт/cookies.txt подключён" else "Cookies: не задан (при проверке YouTube)",
                    hasCustom = settings.hasCookiesFile,
                    onPick = onPickCookiesFile,
                    onReset = onClearCookiesFile,
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenYouTubeWebLogin,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Войти в YouTube", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            if (!netBusy) {
                                netBusy = true
                                scope.launch {
                                    updateMessage = onTestNetworkConnection().fold(
                                        onSuccess = { it },
                                        onFailure = { "Сеть недоступна: ${it.message}" },
                                    )
                                    netBusy = false
                                }
                            }
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (netBusy) "..." else "Тест YTM", maxLines = 1)
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = poDraft,
                    onValueChange = { poDraft = it },
                    label = { Text("YouTube PO-Token (опционально)") },
                    placeholder = { Text("web.player+...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = {
                        if (!isUpdating) {
                            isUpdating = true
                            updateMessage = null
                            scope.launch {
                                val res = onUpdateYtDlp()
                                updateMessage = res.getOrElse { "Ошибка обновления: ${it.message}" }
                                isUpdating = false
                            }
                        }
                    },
                    enabled = !isUpdating,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isUpdating) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Обновление yt-dlp...")
                    } else {
                        Icon(Icons.Default.SystemUpdateAlt, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Обновить yt-dlp")
                    }
                }

                updateMessage?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 5.5 Profile Backup & PC Wi-Fi Sync
        item {
            SectionCard(title = "Профиль, бэкап и перенос с ПК") {
                Text(
                    text = "Экспорт и импорт подписок, плейлистов, быстрых тегов и истории (JSON совместим с ПК-версией) или перенос музыки по Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onExportProfileJson,
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Экспорт JSON", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportProfileJson,
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Импорт JSON", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onOpenLanSync,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Получить треки и профиль с ПК (Wi-Fi / QR)")
                }
            }
        }

        // 6. App Self-Update (GitHub Releases)
        item {
            SectionCard(title = "Автозагрузка и движок") {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val app = ctx.applicationContext as com.pontropy.ytplayer.YTPlayerApplication
                var enabled by remember { mutableStateOf(SmartLists.enabled(ctx)) }
                var subscriptions by remember { mutableStateOf(SmartLists.all(ctx)) }
                var report by remember { mutableStateOf(SmartLists.status(ctx)) }
                var busy by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Проверять обновления yt-dlp раз в сутки", Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked=enabled,onCheckedChange={ enabled=it; SmartLists.configure(ctx,settings,it) })
                }
                Text("Чтобы следить за музыкой, откройте ссылку на плейлист и включите автозагрузку. Проверка по расписанию подписок.",style=MaterialTheme.typography.bodySmall)
                for (sub in subscriptions) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(sub.name,Modifier.weight(1f),maxLines=2)
                        androidx.compose.material3.TextButton(onClick = {
                            SmartLists.set(ctx,settings,sub.url,null)
                            subscriptions=SmartLists.all(ctx)
                        }) { Text("Отключить") }
                    }
                }
                if (subscriptions.isNotEmpty()) Button(enabled=!busy,onClick={
                    busy=true
                    scope.launch {
                        try { report=SmartLists.sync(app,false) }
                        catch (e:kotlinx.coroutines.CancellationException) { throw e }
                        catch (_:Exception) { report="Не удалось проверить плейлисты" }
                        finally { busy=false }
                    }
                }) { Text(if (busy) "Проверка…" else "Проверить плейлисты") }
                if (report.isNotBlank()) Text(report,style=MaterialTheme.typography.bodySmall)
            }

            SectionCard(title = "Обновление приложения") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Автопроверка при запуске", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.autoCheckAppUpdates,
                        onCheckedChange = onAutoCheckAppUpdatesToggle,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = buildString {
                        append("Текущая версия: v$appVersion")
                        if (isDemoBuild) append(" (локальная бета demo)")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(10.dp))

                if (isDemoBuild) {
                    Text(
                        text = "Автообновление отключено в локальной demo-сборке.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else when (updateState) {
                    is AppUpdateUiState.Idle -> {
                        OutlinedButton(
                            onClick = onCheckAppUpdate,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Проверить обновления")
                        }
                    }

                    is AppUpdateUiState.Checking -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Проверяем последний релиз на GitHub...", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    is AppUpdateUiState.UpToDate -> {
                        Text(
                            text = "Установлена актуальная сборка • последний релиз на GitHub: ${updateState.latestRelease.tagName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onCheckAppUpdate,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Проверить снова")
                        }
                    }

                    is AppUpdateUiState.Available -> {
                        val rel = updateState.release
                        Text(
                            text = "Доступно обновление: ${rel.releaseName} (${rel.tagName})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (rel.apkSizeBytes > 0L) {
                            Text(
                                text = "Размер APK: ${formatFileSize(rel.apkSizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rel.notes.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = rel.notes,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { onDownloadAppUpdate(rel) },
                            enabled = !rel.apkUrl.isNullOrBlank(),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Скачать и установить APK")
                        }
                    }

                    is AppUpdateUiState.Downloading -> {
                        Text(
                            text = "Скачивание ${updateState.release.tagName}: ${updateState.percent ?: 0}%",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(6.dp))
                        val pct = updateState.percent
                        if (pct != null) {
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    is AppUpdateUiState.ReadyToInstall -> {
                        Text(
                            text = "APK ${updateState.release.tagName} загружен и готов к установке.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { onInstallAppUpdate(updateState.apkFile, updateState.release) },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.InstallMobile, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Установить обновление")
                        }
                    }

                    is AppUpdateUiState.Error -> {
                        Text(
                            text = updateState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onCheckAppUpdate,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Повторить проверку")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderPickerRow(
    label: String,
    hasCustom: Boolean,
    onPick: () -> Unit,
    onReset: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = onPick, shape = MaterialTheme.shapes.small) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Выбрать")
        }
        if (hasCustom) {
            TextButton(onClick = onReset) {
                Text("Сброс")
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun ThemePreviewCard(
    mode: AppThemeMode,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val (bg, primary, accent) = when (mode) {
        AppThemeMode.TOKYO_NIGHT -> Triple(Color(0xFF1A1B26), Color(0xFFBB9AF7), Color(0xFFFF9E64))
        AppThemeMode.NOTHING_OS -> Triple(Color(0xFF000000), Color(0xFFD71921), Color(0xFFF4F4F5))
        AppThemeMode.CRIMSON_BLACK -> Triple(Color(0xFF080506), Color(0xFFEF233C), Color(0xFFFF5A6E))
        AppThemeMode.MATERIAL_3_DARK -> Triple(Color(0xFF141218), Color(0xFFD0BCFF), Color(0xFFEFB8C8))
        AppThemeMode.MATERIAL_3_DYNAMIC -> Triple(Color(0xFF1F1B24), Color(0xFFA8C7FA), Color(0xFFC2E7FF))
        AppThemeMode.MATERIAL_3_LIGHT -> Triple(Color(0xFFFEF7FF), Color(0xFF6750A4), Color(0xFF7D5260))
        AppThemeMode.MATRIX -> Triple(Color(0xFF030804), Color(0xFF00E676), Color(0xFF00FFA3))
    }

    OutlinedCard(
        modifier = Modifier
            .width(136.dp)
            .clickable(onClick = onClick),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(bg)
                            .border(1.dp, Color.Gray.copy(alpha = 0.5f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(primary)
                    )
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                }
                if (selected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = "Выбрана",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = mode.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}
