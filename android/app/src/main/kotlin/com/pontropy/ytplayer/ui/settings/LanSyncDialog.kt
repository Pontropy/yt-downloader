package com.pontropy.ytplayer.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.pontropy.ytplayer.data.AppSettings
import com.pontropy.ytplayer.data.AppSettingsRepository
import com.pontropy.ytplayer.data.DownloadHistoryRepository
import com.pontropy.ytplayer.data.LanServerUiState
import com.pontropy.ytplayer.data.LanSyncClient
import com.pontropy.ytplayer.data.LanSyncImportReport
import com.pontropy.ytplayer.data.LanSyncManifest
import com.pontropy.ytplayer.data.LanSyncServer
import com.pontropy.ytplayer.data.MediaLibraryRepository
import com.pontropy.ytplayer.data.ParsedLanTarget
import com.pontropy.ytplayer.ui.formatFileSize
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun LanSyncDialog(
    settings: AppSettings,
    libraryRepository: MediaLibraryRepository,
    settingsRepository: AppSettingsRepository,
    historyRepository: DownloadHistoryRepository,
    lanSyncServer: LanSyncServer? = null,
    onDismiss: () -> Unit,
    onCompleted: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var syncDirection by remember { mutableIntStateOf(0) } // 0 = pull from PC, 1 = send to PC (QR)
    var serverState by remember { mutableStateOf(LanServerUiState()) }
    var serverStarting by remember { mutableStateOf(false) }
    var sendIncludeVideos by remember { mutableStateOf(false) }
    var selectedSendIds by remember {
        mutableStateOf(
            libraryRepository.entries.value
                .filter { !it.isRemoteStream && it.isAudioOnly }
                .map { it.id }
                .toSet(),
        )
    }

    var addressInput by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var activeTarget by remember { mutableStateOf<ParsedLanTarget?>(null) }
    var manifest by remember { mutableStateOf<LanSyncManifest?>(null) }
    var selectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var importPlaylists by remember { mutableStateOf(true) }
    var importProfile by remember { mutableStateOf(true) }
    var connecting by remember { mutableStateOf(false) }
    var transferring by remember { mutableStateOf(false) }
    var progressCurrent by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(1) }
    var progressLabel by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var doneReport by remember { mutableStateOf<LanSyncImportReport?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            lanSyncServer?.stop()
        }
    }

    LaunchedEffect(syncDirection, lanSyncServer) {
        if (syncDirection == 1 && lanSyncServer != null && !serverState.active && !serverStarting) {
            serverStarting = true
            serverState = lanSyncServer.start(
                scope = scope,
                selectedIds = selectedSendIds,
                includeVideos = sendIncludeVideos,
            ) { movedCount ->
                serverState = serverState.copy(transferredTracks = movedCount)
            }
            serverStarting = false
        } else if (syncDirection != 1 && serverState.active) {
            lanSyncServer?.stop()
            serverState = LanServerUiState()
        }
    }

    fun connectWithTarget(parsed: ParsedLanTarget) {
        connecting = true
        errorMsg = null
        doneReport = null
        scope.launch {
            val res = LanSyncClient.fetchManifest(parsed)
            connecting = false
            res.onSuccess { m ->
                activeTarget = parsed
                manifest = m
                val existingNames = libraryRepository.entries.value
                    .map { it.fileName.lowercase(Locale.ROOT) }
                    .toSet()
                selectedIndices = m.tracks
                    .filter { it.filename.lowercase(Locale.ROOT) !in existingNames }
                    .map { it.index }
                    .toSet()
            }.onFailure { err ->
                errorMsg = err.message ?: "Не удалось подключиться к ПК"
            }
        }
    }

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        addressInput = raw
        val parsed = LanSyncClient.parseTarget(raw, pinInput)
        if (parsed != null) {
            pinInput = parsed.token
            connectWithTarget(parsed)
        } else {
            errorMsg = "QR-код не относится к YT Downloader"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!transferring) onDismiss() },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Wi-Fi Синхронизация")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (lanSyncServer != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = syncDirection == 0,
                            onClick = { syncDirection = 0 },
                            label = { Text("📥 С ПК") },
                            modifier = Modifier.weight(1f),
                        )
                        FilterChip(
                            selected = syncDirection == 1,
                            onClick = { syncDirection = 1 },
                            label = { Text("📤 На ПК (QR)") },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (syncDirection == 1 && lanSyncServer != null) {
                    if (serverStarting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Запуск раздачи по Wi-Fi...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (serverState.active) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            serverState.qrBitmap?.let { bmp ->
                                Surface(
                                    color = androidx.compose.ui.graphics.Color.White,
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "QR Wi-Fi",
                                        modifier = Modifier.size(185.dp).padding(8.dp),
                                    )
                                }
                            }
                            Text(
                                text = "Адрес: ${serverState.primaryIp}:${serverState.port}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "PIN-код: ${serverState.token}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Треков: ${serverState.trackCount} • Плейлистов: ${serverState.playlistCount} • Передано: ${serverState.transferredTracks}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "На ПК откройте: 📱 На телефон → 📥 Забрать с телефона",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Включая видеофайлы", style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = sendIncludeVideos,
                                    onCheckedChange = { include ->
                                        sendIncludeVideos = include
                                        selectedSendIds = libraryRepository.entries.value
                                            .filter { !it.isRemoteStream && (it.isAudioOnly || include) }
                                            .map { it.id }
                                            .toSet()
                                        serverStarting = true
                                        scope.launch {
                                            serverState = lanSyncServer.start(
                                                scope = scope,
                                                selectedIds = selectedSendIds,
                                                includeVideos = include,
                                            ) { c ->
                                                serverState = serverState.copy(transferredTracks = c)
                                            }
                                            serverStarting = false
                                        }
                                    },
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        serverStarting = true
                                        scope.launch {
                                            serverState = lanSyncServer.start(
                                                scope = scope,
                                                selectedIds = selectedSendIds,
                                                includeVideos = sendIncludeVideos,
                                            ) { c ->
                                                serverState = serverState.copy(transferredTracks = c)
                                            }
                                            serverStarting = false
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Обновить")
                                }
                                OutlinedButton(
                                    onClick = {
                                        lanSyncServer.stop()
                                        serverState = LanServerUiState()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Стоп")
                                }
                            }
                        }
                    } else {
                        Text(
                            text = serverState.error ?: "Раздача остановлена.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Button(
                            onClick = {
                                serverStarting = true
                                scope.launch {
                                    serverState = lanSyncServer.start(
                                        scope = scope,
                                        selectedIds = selectedSendIds,
                                        includeVideos = sendIncludeVideos,
                                    ) { c ->
                                        serverState = serverState.copy(transferredTracks = c)
                                    }
                                    serverStarting = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.QrCode2, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Запустить раздачу на ПК")
                        }
                    }
                } else {
                val m = manifest
                if (m == null) {
                    Text(
                        text = "На ПК нажмите «📱 На телефон», затем отсканируйте QR-код или введите IP:порт и PIN.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (settings.savedLanPeers.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            settings.savedLanPeers.take(3).forEach { peer ->
                                OutlinedButton(
                                    onClick = { addressInput = "${peer.ip}:${peer.port}" },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        peer.name.ifBlank { "${peer.ip}:${peer.port}" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val opts = ScanOptions().apply {
                                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                setPrompt("Наведите камеру на QR-код YT Downloader")
                                setBeepEnabled(false)
                                setCaptureActivity(PortraitCaptureActivity::class.java)
                                setOrientationLocked(true)
                            }
                            qrLauncher.launch(opts)
                        },
                        enabled = !connecting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Сканировать QR-код")
                    }

                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = { addressInput = it },
                        label = { Text("Адрес (192.168.x.x:порт или ytdl-sync://...)") },
                        placeholder = { Text("192.168.1.10:54321") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it },
                        label = { Text("PIN-код с экрана ПК") },
                        placeholder = { Text("6 цифр") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (connecting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Подключаемся к ПК...", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    Button(
                        onClick = {
                            val parsed = LanSyncClient.parseTarget(addressInput, pinInput)
                            if (parsed == null) {
                                errorMsg = "Укажите адрес:порт и PIN-код (или вставьте ytdl-sync://...)"
                            } else {
                                connectWithTarget(parsed)
                            }
                        },
                        enabled = !connecting && addressInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Подключиться")
                    }
                } else if (doneReport != null) {
                    val rep = doneReport!!
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("Перенос завершён", fontWeight = FontWeight.Bold)
                            }
                            Text("Импортировано треков: ${rep.tracksImported}", style = MaterialTheme.typography.bodySmall)
                            if (rep.tracksSkippedExisting > 0) {
                                Text("Пропущено (уже были): ${rep.tracksSkippedExisting}", style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                "Обложек: ${rep.coversImported} • Текстов .lrc: ${rep.lyricsImported} • Плейлистов: +${rep.playlistsUpdated} • Подписок: +${rep.subscriptionsAdded}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Подключено к ${m.hostName.ifBlank { "ПК" }} • Треков: ${m.tracks.size}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Выбрано треков: ${selectedIndices.size}/${m.tracks.size}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { selectedIndices = m.tracks.map { it.index }.toSet() }) {
                                Text("Все")
                            }
                            TextButton(onClick = { selectedIndices = emptySet() }) {
                                Text("Снять")
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 175.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(m.tracks, key = { it.index }) { tr ->
                            val checked = tr.index in selectedIndices
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !transferring) {
                                        selectedIndices = if (checked) selectedIndices - tr.index else selectedIndices + tr.index
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !transferring,
                                    onCheckedChange = {
                                        selectedIndices = if (checked) selectedIndices - tr.index else selectedIndices + tr.index
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tr.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            tr.artist.takeIf { it.isNotBlank() },
                                            tr.format,
                                            formatFileSize(tr.sizeBytes),
                                            if (tr.hasCover) "🖼" else null,
                                            if (tr.hasLrc) ".lrc" else null,
                                        ).joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Плейлисты и избранное (${m.playlists.size})", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = importPlaylists, enabled = !transferring, onCheckedChange = { importPlaylists = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Подписки, теги и история (${m.profile.subscribedChannels.size})", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = importProfile, enabled = !transferring, onCheckedChange = { importProfile = it })
                    }

                    if (transferring) {
                        val frac = (progressCurrent.toFloat() / progressTotal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Перенос $progressCurrent / $progressTotal: $progressLabel",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Button(
                            onClick = {
                                val t = activeTarget ?: return@Button
                                transferring = true
                                errorMsg = null
                                scope.launch {
                                    val res = LanSyncClient.importFromLan(
                                        context = context,
                                        target = t,
                                        manifest = m,
                                        selectedIndices = selectedIndices,
                                        importPlaylistsAndFavs = importPlaylists,
                                        importProfile = importProfile,
                                        libraryRepository = libraryRepository,
                                        settingsRepository = settingsRepository,
                                        historyRepository = historyRepository,
                                        settings = settings,
                                        onProgress = { cur, tot, lbl ->
                                            progressCurrent = cur
                                            progressTotal = tot
                                            progressLabel = lbl
                                        },
                                    )
                                    transferring = false
                                    res.onSuccess { rep ->
                                        doneReport = rep
                                        onCompleted("Перенесено с ПК: ${rep.tracksImported} треков")
                                    }.onFailure { err ->
                                        errorMsg = err.message ?: "Ошибка при переносе файлов"
                                    }
                                }
                            },
                            enabled = selectedIndices.isNotEmpty() || importPlaylists || importProfile,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Начать перенос")
                        }
                    }
                }

                errorMsg?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                }
            }
        },
        confirmButton = {
            if (doneReport != null) {
                Button(onClick = onDismiss) { Text("Готово") }
            }
        },
        dismissButton = {
            if (doneReport == null) {
                TextButton(enabled = !transferring, onClick = onDismiss) {
                    Text("Закрыть")
                }
            }
        },
    )
}
