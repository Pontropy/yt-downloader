package com.pontropy.ytplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

data class LanServerUiState(
    val active: Boolean = false,
    val primaryIp: String = "",
    val port: Int = 0,
    val token: String = "",
    val syncUrl: String = "",
    val httpUrl: String = "",
    val altUrls: List<String> = emptyList(),
    val qrBitmap: Bitmap? = null,
    val hostName: String = "",
    val trackCount: Int = 0,
    val playlistCount: Int = 0,
    val transferredTracks: Int = 0,
    val error: String? = null,
)

/**
 * Lightweight embedded LAN HTTP transfer server on Android for Phone -> PC sync (3.1).
 * Exposes the exact same HTTP + JSON manifest schema as Desktop `lan_sync.rs`.
 */
class LanSyncServer(
    private val context: Context,
    private val libraryRepository: MediaLibraryRepository,
    private val settingsRepository: AppSettingsRepository,
    private val historyRepository: DownloadHistoryRepository,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptJob: Job? = null
    @Volatile
    private var currentToken: String = ""
    @Volatile
    private var currentTrackFiles: List<File> = emptyList()
    @Volatile
    private var currentEntries: List<MediaEntry> = emptyList()
    @Volatile
    private var currentManifestJson: String = "{}"
    private val transferredCount = AtomicInteger(0)
    private val startGeneration = AtomicLong(0L)
    private val startMutex = Mutex()
    private val activeClientSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun start(
        scope: CoroutineScope,
        selectedIds: Set<String>? = null,
        includeVideos: Boolean = false,
        onTransferUpdate: (Int) -> Unit,
    ): LanServerUiState = withContext(Dispatchers.IO) {
        startMutex.withLock {
            stopInternal(bumpGeneration = false)
            val myGen = startGeneration.incrementAndGet()
            var createdSocket: ServerSocket? = null
        runCatching {
            val socket = ServerSocket(0)
            createdSocket = socket
            if (myGen != startGeneration.get()) {
                runCatching { socket.close() }
                return@withContext LanServerUiState(active = false)
            }
            serverSocket = socket
            val port = socket.localPort
            val ips = detectLanIpv4Addresses()
            val primaryIp = ips.firstOrNull() ?: "127.0.0.1"
            val hostName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android-Phone" }
            val pin = "%06d".format(Locale.US, Random.nextInt(100_000, 1_000_000))
            currentToken = pin
            transferredCount.set(0)

            val settings = settingsRepository.settingsFlow.first()
            val allCandidateMedia = libraryRepository.entries.value.filter { entry ->
                !entry.isRemoteStream &&
                    (entry.isAudioOnly || includeVideos) &&
                    (selectedIds == null || entry.id in selectedIds)
            }
            val playlists = libraryRepository.playlists.value
            val history = historyRepository.entries.value
            val profile = ProfileBackupManager.buildBackup(settings, libraryRepository.entries.value, playlists, history)

            val trackFiles = mutableListOf<File>()
            val servedEntries = mutableListOf<MediaEntry>()
            val manifestItems = mutableListOf<LanTrackManifestItem>()
            allCandidateMedia.forEach { entry ->
                if (myGen != startGeneration.get() || socket.isClosed) {
                    runCatching { socket.close() }
                    return@withContext LanServerUiState(active = false)
                }
                val f = File(entry.filePath)
                if (!f.isFile) return@forEach
                val trackIdx = trackFiles.size
                trackFiles.add(f)
                servedEntries.add(entry)
                val lrcFile = entry.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    ?: LyricsClient.lrcSidecarForAudio(f).takeIf { it.isFile }
                val hasCover = hasCoverForEntry(entry, f)
                manifestItems.add(
                    LanTrackManifestItem(
                        index = trackIdx,
                        id = entry.id,
                        filename = f.name,
                        title = entry.title,
                        artist = entry.artist,
                        album = entry.album,
                        format = entry.extension,
                        durationSeconds = entry.durationSeconds,
                        sizeBytes = f.length(),
                        hasLrc = lrcFile != null,
                        hasCover = hasCover,
                        downloadPath = "/api/track/$trackIdx",
                        lrcPath = if (lrcFile != null) "/api/lrc/$trackIdx" else null,
                        coverPath = if (hasCover) "/api/cover/$trackIdx" else null,
                        genre = entry.genre,
                        year = entry.year,
                        trackNumber = entry.trackNumber,
                        isVideo = !entry.isAudioOnly,
                    )
                )
            }
            if (myGen != startGeneration.get() || socket.isClosed) {
                runCatching { socket.close() }
                return@withContext LanServerUiState(active = false)
            }
            currentTrackFiles = trackFiles
            currentEntries = servedEntries

            val entriesById = servedEntries.associateBy { it.id }
            val manifestPlaylists = playlists.map { pl ->
                LanPlaylistManifestItem(
                    id = pl.id,
                    name = pl.name,
                    trackFilenames = pl.entryIds.mapNotNull { eid -> entriesById[eid]?.let { File(it.filePath).name } },
                )
            }.filter { it.trackFilenames.isNotEmpty() || selectedIds == null }
            val favoriteFilenames = servedEntries.filter { it.isFavorite }.map { File(it.filePath).name }

            val manifest = LanSyncManifest(
                app = "YT Downloader",
                version = com.pontropy.ytplayer.BuildConfig.VERSION_NAME,
                hostName = hostName,
                tracks = manifestItems,
                playlists = manifestPlaylists,
                favoriteFilenames = favoriteFilenames,
                profile = profile,
            )
            currentManifestJson = json.encodeToString(manifest)

            val encodedName = URLEncoder.encode(hostName, "UTF-8")
            val syncUrl = "ytdl-sync://$primaryIp:$port?token=$pin&name=$encodedName"
            val qrBitmap = runCatching {
                BarcodeEncoder().encodeBitmap(syncUrl, BarcodeFormat.QR_CODE, 480, 480)
            }.getOrNull()

            if (myGen != startGeneration.get() || socket.isClosed) {
                runCatching { socket.close() }
                return@withContext LanServerUiState(active = false)
            }

            val launchedAccept = serverScope.launch {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch {
                        try {
                            handleClient(client) {
                                onTransferUpdate(transferredCount.incrementAndGet())
                            }
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
            if (myGen != startGeneration.get() || socket.isClosed) {
                launchedAccept.cancel()
                runCatching { socket.close() }
                return@withContext LanServerUiState(active = false)
            }
            acceptJob = launchedAccept

            LanServerUiState(
                active = true,
                primaryIp = primaryIp,
                port = port,
                token = pin,
                syncUrl = syncUrl,
                httpUrl = "http://$primaryIp:$port",
                altUrls = ips.drop(1).map { "http://$it:$port" },
                qrBitmap = qrBitmap,
                hostName = hostName,
                trackCount = manifestItems.size,
                playlistCount = manifestPlaylists.size,
                transferredTracks = 0,
            )
        }.getOrElse { err ->
            runCatching { createdSocket?.close() }
            if (serverSocket === createdSocket) serverSocket = null
            if (err is kotlinx.coroutines.CancellationException) throw err
            LanServerUiState(active = false, error = err.message ?: "Не удалось запустить сервер")
        }
        }
    }

    fun stop() {
        stopInternal(bumpGeneration = true)
    }

    private fun stopInternal(bumpGeneration: Boolean) {
        if (bumpGeneration) {
            startGeneration.incrementAndGet()
        }
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeClientSockets.forEach { sock ->
            runCatching { sock.close() }
        }
        activeClientSockets.clear()
        currentToken = ""
        currentTrackFiles = emptyList()
        currentEntries = emptyList()
        currentManifestJson = "{}"
    }

    private fun readBoundedHttpLine(input: BufferedInputStream, maxBytes: Int = 8_192): String? {
        val baos = ByteArrayOutputStream(128)
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (!sawAny) null else baos.toString(Charsets.UTF_8.name())
            }
            sawAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (baos.size() >= maxBytes) {
                    throw IllegalArgumentException("HTTP line exceeds $maxBytes bytes")
                }
                baos.write(b)
            }
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private fun handleClient(socket: Socket, onTrackServed: () -> Unit) {
        activeClientSockets.add(socket)
        try {
            socket.use { sock ->
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readBoundedHttpLine(input, 8_192) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val fullTarget = parts[1]

                val headers = HashMap<String, String>()
                var headerCount = 0
                var headerBytes = 0
                while (true) {
                    val h = readBoundedHttpLine(input, 8_192) ?: break
                    if (h.isEmpty()) break
                    headerCount++
                    headerBytes += h.length
                    if (headerCount > 64 || headerBytes > 32_768) {
                        val outErr = BufferedOutputStream(sock.getOutputStream())
                        writeBytesResponse(
                            outErr,
                            "431 Request Header Fields Too Large",
                            "text/plain",
                            "Headers too large".toByteArray(),
                            sendBody = method != "HEAD",
                        )
                        return
                    }
                    val colon = h.indexOf(':')
                    if (colon > 0) {
                        headers[h.substring(0, colon).trim().lowercase(Locale.US)] = h.substring(colon + 1).trim()
                    }
                }

                val out = BufferedOutputStream(sock.getOutputStream())
                if (method != "GET" && method != "HEAD") {
                    writeBytesResponse(out, "405 Method Not Allowed", "text/plain", "Method Not Allowed".toByteArray())
                    return
                }
                val sendBody = method != "HEAD"

                val qIdx = fullTarget.indexOf('?')
                val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
                val query = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""
                val queryMap = query.split('&').mapNotNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        pair.substring(0, eq) to runCatching {
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                        }.getOrDefault("")
                    } else null
                }.toMap()

                if (path == "/api/ping") {
                    writeBytesResponse(out, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}".toByteArray(), sendBody)
                    return
                }

                val reqToken = extractRequestToken(queryMap, headers)
                val tokOk = currentToken.isNotBlank() &&
                    MessageDigest.isEqual(reqToken.toByteArray(Charsets.UTF_8), currentToken.toByteArray(Charsets.UTF_8))
                if (!tokOk) {
                    writeBytesResponse(out, "401 Unauthorized", "text/plain; charset=utf-8", "Invalid PIN".toByteArray(), sendBody)
                    return
                }

                when {
                    path == "/api/manifest" -> {
                        writeBytesResponse(out, "200 OK", "application/json; charset=utf-8", currentManifestJson.toByteArray(Charsets.UTF_8), sendBody)
                    }
                    path.startsWith("/api/track/") -> {
                        val idx = path.removePrefix("/api/track/").toIntOrNull()
                        val file = idx?.let { currentTrackFiles.getOrNull(it) }
                        if (file == null || !file.isFile) {
                            writeBytesResponse(out, "404 Not Found", "text/plain", "Track not found".toByteArray(), sendBody)
                            return
                        }
                        serveTrackFile(out, method, file, headers["range"], onTrackServed)
                    }
                    path.startsWith("/api/lrc/") -> {
                        val idx = path.removePrefix("/api/lrc/").toIntOrNull()
                        val file = idx?.let { currentTrackFiles.getOrNull(it) }
                        val entry = idx?.let { currentEntries.getOrNull(it) }
                        val lrcFile = entry?.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                            ?: file?.let { LyricsClient.lrcSidecarForAudio(it) }?.takeIf { it.isFile }
                        if (lrcFile == null) {
                            writeBytesResponse(out, "404 Not Found", "text/plain", "No lyrics".toByteArray(), sendBody)
                        } else {
                            writeBytesResponse(out, "200 OK", "text/plain; charset=utf-8", lrcFile.readBytes(), sendBody)
                        }
                    }
                    path.startsWith("/api/cover/") -> {
                        val idx = path.removePrefix("/api/cover/").toIntOrNull()
                        val file = idx?.let { currentTrackFiles.getOrNull(it) }
                        val entry = idx?.let { currentEntries.getOrNull(it) }
                        val coverBytes = if (file != null) extractCoverBytesForEntry(entry, file) else null
                        if (coverBytes == null) {
                            writeBytesResponse(out, "404 Not Found", "text/plain", "No cover".toByteArray(), sendBody)
                        } else {
                            val isPng = coverBytes.size >= 4 && coverBytes[0] == 0x89.toByte() && coverBytes[1] == 0x50.toByte()
                            val covMime = if (isPng) "image/png" else "image/jpeg"
                            writeBytesResponse(out, "200 OK", covMime, coverBytes, sendBody)
                        }
                    }
                    else -> {
                        writeBytesResponse(out, "404 Not Found", "text/plain", "Not Found".toByteArray(), sendBody)
                    }
                }
            }
        } finally {
            activeClientSockets.remove(socket)
        }
    }

    private fun serveTrackFile(
        out: BufferedOutputStream,
        method: String,
        file: File,
        rangeHeader: String?,
        onTrackServed: () -> Unit,
    ) {
        val len = file.length()
        var start = 0L
        var end = (len - 1L).coerceAtLeast(0L)
        var status = "200 OK"
        var hasRange = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            val parsedRange = parseHttpRangeHeader(rangeHeader, len)
            if (parsedRange != null) {
                start = parsedRange.first
                end = parsedRange.last
                status = "206 Partial Content"
                hasRange = true
            }
        }

        val chunkLen = if (len == 0L) 0L else (end - start + 1L)
        val mime = when (file.extension.lowercase(Locale.US)) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            else -> "application/octet-stream"
        }
        val sb = StringBuilder()
            .append("HTTP/1.1 ").append(status).append("\r\n")
            .append("Content-Type: ").append(mime).append("\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("Content-Length: ").append(chunkLen).append("\r\n")
        if (hasRange) {
            sb.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))

        if (method == "GET" && chunkLen > 0L) {
            var remaining = chunkLen
            FileInputStream(file).use { fis ->
                if (start > 0L) fis.channel.position(start)
                val buf = ByteArray(65_536)
                while (remaining > 0L) {
                    val want = minOf(buf.size.toLong(), remaining).toInt()
                    val n = fis.read(buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
            }
            if (remaining == 0L && (start + chunkLen >= len || chunkLen == len)) {
                onTrackServed()
            }
        }
        out.flush()
    }

    private fun writeBytesResponse(
        out: BufferedOutputStream,
        status: String,
        contentType: String,
        body: ByteArray,
        sendBody: Boolean = true,
    ) {
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        if (sendBody && body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private fun hasCoverForEntry(entry: MediaEntry?, file: File): Boolean {
        val thumb = entry?.thumbnailUrl.orEmpty()
        if (thumb.startsWith("file://", ignoreCase = true)) {
            val f = runCatching { android.net.Uri.parse(thumb).path?.let(::File) }.getOrNull()
            if (f != null && f.isFile && f.length() >= 256L) return true
        }
        val parent = file.parentFile
        if (parent != null && parent.isDirectory) {
            for (cand in listOf("${file.nameWithoutExtension}.jpg", "${file.nameWithoutExtension}.png")) {
                val sf = File(parent, cand)
                if (sf.isFile && sf.length() >= 256L) return true
            }
        }
        return extractCoverBytes(file) != null
    }

    private fun extractCoverBytesForEntry(entry: MediaEntry?, file: File): ByteArray? {
        extractCoverBytes(file)?.let { return it }
        val thumb = entry?.thumbnailUrl.orEmpty()
        if (thumb.startsWith("file://", ignoreCase = true)) {
            val f = runCatching { android.net.Uri.parse(thumb).path?.let(::File) }.getOrNull()
            if (f != null && f.isFile && f.length() in 256L..8_000_000L) {
                return runCatching { f.readBytes() }.getOrNull()
            }
        }
        val parent = file.parentFile
        if (parent != null && parent.isDirectory) {
            for (cand in listOf("${file.nameWithoutExtension}.jpg", "${file.nameWithoutExtension}.png")) {
                val sf = File(parent, cand)
                if (sf.isFile && sf.length() in 256L..8_000_000L) {
                    return runCatching { sf.readBytes() }.getOrNull()
                }
            }
        }
        return null
    }

    private fun extractCoverBytes(file: File): ByteArray? = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            mmr.embeddedPicture
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrNull()

    companion object {
        internal fun extractRequestToken(
            queryMap: Map<String, String>,
            headers: Map<String, String>,
        ): String {
            val bearerToken = headers["authorization"]
                ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                ?.substring(7)
                ?.trim()
                .orEmpty()
            return queryMap["token"].orEmpty()
                .ifBlank { headers["x-sync-token"].orEmpty() }
                .ifBlank { bearerToken }
        }

        fun detectLanIpv4Addresses(): List<String> {
            val wifiLan = mutableListOf<String>()
            val otherPrivate = mutableListOf<String>()
            val vpnOrCell = mutableListOf<String>()
            val others = mutableListOf<String>()
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val ifName = (iface.name.orEmpty() + " " + iface.displayName.orEmpty()).lowercase(Locale.US)
                    val isWifi = "wlan" in ifName || "wifi" in ifName || "eth" in ifName || "ap" in ifName
                    val isTunnelOrCell = "tun" in ifName || "tap" in ifName || "ppp" in ifName || "rmnet" in ifName || "ccmni" in ifName || "wg" in ifName
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val s = addr.hostAddress ?: continue
                            val isPriv = s.startsWith("192.168.") || s.startsWith("10.") || s.startsWith("172.")
                            val target = when {
                                isPriv && isWifi -> wifiLan
                                isPriv && isTunnelOrCell -> vpnOrCell
                                isPriv && s.startsWith("192.168.") -> wifiLan
                                isPriv -> otherPrivate
                                else -> others
                            }
                            if (s !in target) target.add(s)
                        }
                    }
                }
            }
            return (wifiLan + otherPrivate + vpnOrCell + others).distinct()
        }
    }
}

internal fun parseHttpRangeHeader(rangeHeader: String?, fileLength: Long): LongRange? {
    if (fileLength <= 0L || rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=")) return null
    val spec = rangeHeader.removePrefix("bytes=").trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    val s = spec.substring(0, dash).toLongOrNull() ?: return null
    if (s !in 0 until fileLength) return null
    val endStr = spec.substring(dash + 1)
    val e = if (endStr.isEmpty()) {
        null
    } else {
        endStr.toLongOrNull() ?: return null
    }
    val candEnd = (e ?: (fileLength - 1L)).coerceAtMost(fileLength - 1L)
    return if (candEnd >= s) s..candEnd else null
}
