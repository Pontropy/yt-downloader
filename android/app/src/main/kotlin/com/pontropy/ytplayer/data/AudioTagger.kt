package com.pontropy.ytplayer.data

import android.content.Context
import android.net.Uri
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Uses the bundled ffmpeg binary (libffmpeg.so from youtubedl-ffmpeg) to embed
 * clean title/artist/album/genre/year/track tags and cover art into audio files.
 */
object AudioTagger {

    fun retagAudioFile(
        context: Context,
        audioFile: File,
        title: String,
        artist: String,
        album: String,
        coverUrl: String?,
        genre: String = "",
        year: String = "",
        trackNumber: String = "",
        coverLocalPath: String? = null,
        clearEmptyOptional: Boolean = false,
    ): Boolean {
        if (!audioFile.isFile || !audioFile.exists()) return false
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val ffmpegBin = File(nativeDir, "libffmpeg.so")
        if (!ffmpegBin.isFile) return false

        val ext = audioFile.extension.lowercase()
        val supportsAttachedCover = ext in setOf("mp3", "m4a", "mp4", "flac")
        val uniq = UUID.randomUUID().toString().take(8)
        val tmpOut = File(audioFile.parentFile, ".tag_tmp_${System.currentTimeMillis()}_$uniq.$ext")
        var downloadedTempCover: File? = null
        var proc: Process? = null

        return try {
            val coverSourceFile: File? = if (supportsAttachedCover) {
                val explicitLocal = coverLocalPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile && it.length() >= 256L }
                val uriFile = if (explicitLocal == null && !coverUrl.isNullOrBlank() && coverUrl.startsWith("file://", ignoreCase = true)) {
                    runCatching { Uri.parse(coverUrl).path?.let(::File) }.getOrNull()?.takeIf { it.isFile && it.length() >= 256L }
                } else null
                explicitLocal ?: uriFile ?: run {
                    if (!coverUrl.isNullOrBlank() && coverUrl.startsWith("http", ignoreCase = true)) {
                        downloadedTempCover = downloadTempCover(context, coverUrl)
                        downloadedTempCover
                    } else null
                }
            } else null

            val cmd = mutableListOf(ffmpegBin.absolutePath, "-y", "-nostdin", "-hide_banner", "-loglevel", "error")
            cmd += listOf("-i", audioFile.absolutePath)
            val validCover = coverSourceFile?.takeIf { it.isFile && it.length() >= 256L }
            if (validCover != null) {
                cmd += listOf("-i", validCover.absolutePath)
                cmd += listOf("-map", "0:a", "-map", "1:v")
                cmd += listOf("-c:a", "copy", "-c:v", "mjpeg")
                if (ext == "mp3") {
                    cmd += listOf("-id3v2_version", "3", "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)")
                } else {
                    cmd += listOf("-disposition:v", "attached_pic")
                }
            } else {
                // Preserve any existing attached cover stream when editing text tags only
                cmd += listOf("-map", "0:a", "-map", "0:v?", "-c", "copy")
                if (ext == "mp3") {
                    cmd += listOf("-id3v2_version", "3")
                }
            }

            if (title.isNotBlank()) cmd += listOf("-metadata", "title=$title")
            if (artist.isNotBlank() || clearEmptyOptional) cmd += listOf("-metadata", "artist=$artist")
            if (album.isNotBlank() || clearEmptyOptional) cmd += listOf("-metadata", "album=$album")
            if (genre.isNotBlank() || clearEmptyOptional) cmd += listOf("-metadata", "genre=$genre")
            if (year.isNotBlank() || clearEmptyOptional) cmd += listOf("-metadata", "date=$year")
            if (trackNumber.isNotBlank() || clearEmptyOptional) cmd += listOf("-metadata", "track=$trackNumber")
            cmd += tmpOut.absolutePath

            val ffmpegLibDir = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
            val pythonLibDir = File(context.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib")
            if (!ffmpegLibDir.isDirectory || !pythonLibDir.isDirectory) {
                synchronized(com.pontropy.ytplayer.YTPlayerApplication.engineProcessLock) {
                    if (!ffmpegLibDir.isDirectory) {
                        runCatching { com.yausername.ffmpeg.FFmpeg.getInstance().init(context) }
                    }
                    if (!pythonLibDir.isDirectory) {
                        runCatching { com.yausername.youtubedl_android.YoutubeDL.getInstance().init(context) }
                    }
                }
            }
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            val env = pb.environment()
            val prevLd = env["LD_LIBRARY_PATH"].orEmpty()
            val ldEntries = buildList {
                if (ffmpegLibDir.isDirectory) add(ffmpegLibDir.absolutePath)
                if (pythonLibDir.isDirectory) add(pythonLibDir.absolutePath)
                add(nativeDir.absolutePath)
                if (prevLd.isNotBlank()) add(prevLd)
            }.distinct()
            env["LD_LIBRARY_PATH"] = ldEntries.joinToString(":")
            val started = pb.start()
            proc = started
            runCatching { started.outputStream.close() }
            val drainThread = Thread {
                runCatching {
                    started.inputStream.use { input ->
                        val sink = ByteArray(4096)
                        while (input.read(sink) != -1) {
                            // discard output
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                started.waitFor(20, TimeUnit.SECONDS)
            } else {
                started.waitFor()
                true
            }
            if (!finished) {
                started.destroyForcibly()
                drainThread.join(300)
                return false
            }
            drainThread.join(1_000)
            if (started.exitValue() == 0 && tmpOut.isFile && tmpOut.length() > 1024L) {
                val backup = File(audioFile.parentFile, ".tag_bak_${System.currentTimeMillis()}_$uniq.$ext")
                if (audioFile.renameTo(backup)) {
                    val replaced = tmpOut.renameTo(audioFile) || runCatching {
                        tmpOut.copyTo(audioFile, overwrite = true)
                        true
                    }.getOrDefault(false)
                    if (replaced && audioFile.length() > 1024L) {
                        backup.delete()
                        true
                    } else {
                        runCatching {
                            audioFile.delete()
                            backup.renameTo(audioFile)
                        }
                        false
                    }
                } else {
                    false
                }
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching {
                proc?.let { if (it.isAlive) it.destroyForcibly() }
            }
            tmpOut.delete()
            downloadedTempCover?.delete()
        }
    }

    private fun downloadTempCover(context: Context, coverUrl: String): File? {
        val dest = File(context.cacheDir, "cover_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            }
            if (conn.responseCode !in 200..299) return null
            val ctype = conn.contentType.orEmpty().lowercase()
            if (ctype.isNotBlank() && !ctype.startsWith("image/")) return null
            if (conn.contentLengthLong > 8_388_608L) return null
            var tooLarge = false
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 8_388_608L) {
                            tooLarge = true
                            break
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (tooLarge) {
                dest.delete()
                return null
            }
            if (dest.length() in 256L..8_388_608L) dest else {
                dest.delete()
                null
            }
        } catch (_: Throwable) {
            dest.delete()
            null
        } finally {
            conn?.disconnect()
        }
    }
}
