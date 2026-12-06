package com.pontropy.ytplayer.data

import android.content.Context
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Uses the bundled ffmpeg binary (libffmpeg.so from youtubedl-ffmpeg) to embed
 * clean title/artist/album tags and cover art into downloaded or edited audio files.
 */
object AudioTagger {

    fun retagAudioFile(
        context: Context,
        audioFile: File,
        title: String,
        artist: String,
        album: String,
        coverUrl: String?,
    ): Boolean {
        if (!audioFile.isFile || !audioFile.exists()) return false
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val ffmpegBin = File(nativeDir, "libffmpeg.so")
        if (!ffmpegBin.isFile) return false

        val ext = audioFile.extension.lowercase()
        val supportsAttachedCover = ext in setOf("mp3", "m4a", "aac", "mp4")
        val tmpOut = File(audioFile.parentFile, ".tag_tmp_${System.currentTimeMillis()}.$ext")
        var coverFile: File? = null

        return try {
            if (supportsAttachedCover && !coverUrl.isNullOrBlank() && coverUrl.startsWith("http")) {
                coverFile = downloadTempCover(context, coverUrl)
            }

            val cmd = mutableListOf(ffmpegBin.absolutePath, "-y", "-hide_banner", "-loglevel", "error")
            cmd += listOf("-i", audioFile.absolutePath)
            val cf = coverFile
            val hasCover = cf != null && cf.isFile && cf.length() > 512L
            if (hasCover) {
                cmd += listOf("-i", cf.absolutePath)
                cmd += listOf("-map", "0:a", "-map", "1:v")
                cmd += listOf("-c", "copy")
                if (ext == "mp3") {
                    cmd += listOf("-id3v2_version", "3", "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)")
                } else {
                    cmd += listOf("-disposition:v", "attached_pic")
                }
            } else {
                cmd += listOf("-map", "0:a", "-c", "copy")
                if (ext == "mp3") {
                    cmd += listOf("-id3v2_version", "3")
                }
            }

            if (title.isNotBlank()) cmd += listOf("-metadata", "title=$title")
            if (artist.isNotBlank()) cmd += listOf("-metadata", "artist=$artist")
            if (album.isNotBlank()) cmd += listOf("-metadata", "album=$album")
            cmd += tmpOut.absolutePath

            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            val env = pb.environment()
            val prevLd = env["LD_LIBRARY_PATH"].orEmpty()
            env["LD_LIBRARY_PATH"] = if (prevLd.isBlank()) nativeDir.absolutePath else "${nativeDir.absolutePath}:$prevLd"
            val proc = pb.start()
            val finished = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                proc.waitFor(20, TimeUnit.SECONDS)
            } else {
                proc.waitFor() == 0
            }
            if (!finished) {
                proc.destroyForcibly()
                return false
            }
            if (proc.exitValue() == 0 && tmpOut.isFile && tmpOut.length() > 1024L) {
                val backup = File(audioFile.parentFile, ".tag_bak_${System.currentTimeMillis()}.$ext")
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
            tmpOut.delete()
            coverFile?.delete()
        }
    }

    private fun downloadTempCover(context: Context, coverUrl: String): File? {
        val dest = File(context.cacheDir, "cover_${System.currentTimeMillis()}.jpg")
        return try {
            val conn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            if (dest.length() > 512L) dest else {
                dest.delete()
                null
            }
        } catch (_: Throwable) {
            dest.delete()
            null
        }
    }
}
