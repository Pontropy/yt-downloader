package com.pontropy.ytplayer.data

import android.content.Context
import com.pontropy.ytplayer.YTPlayerApplication
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.*

internal object EngineUpdate {
    private fun <T> read(url: String, block: (InputStream) -> T): T {
        val c = URL(url).openConnection() as HttpsURLConnection
        return try {
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "YT-Downloader-Android")
            check(c.responseCode == 200 && c.url.protocol == "https") { "Не удалось получить релиз yt-dlp" }
            c.inputStream.use(block)
        } finally { c.disconnect() }
    }

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(65536)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                hash.update(b, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    @Synchronized fun stable(ctx: Context): String {
        val release = read("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest") { input ->
            val maxJsonBytes = 2 * 1024 * 1024
            val baos = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                check(total <= maxJsonBytes) { "Ответ GitHub слишком большой" }
                baos.write(buf, 0, n)
            }
            Json.parseToJsonElement(baos.toString("UTF-8")).jsonObject
        }
        val asset = release.getValue("assets").jsonArray.map { it.jsonObject }
            .first { it["name"]?.jsonPrimitive?.content == "yt-dlp" }
        val expected = asset["digest"]?.jsonPrimitive?.content.orEmpty().lowercase()
        val tag = release.getValue("tag_name").jsonPrimitive.content
        check(tag.matches(Regex("""\d{4}\.\d{2}\.\d{2}(\.\d+)?""")) && expected.matches(Regex("sha256:[0-9a-f]{64}"))) {
            "Нет контрольной суммы стабильной версии. Текущий движок сохранён"
        }
        val target = File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        check(target.isFile) { "Движок ещё не готов" }
        if ("sha256:" + digest(target) == expected) return "yt-dlp $tag уже установлен"
        val tmp = File.createTempFile("update-", ".tmp", target.parentFile)
        try {
            read("https://github.com/yt-dlp/yt-dlp/releases/download/$tag/yt-dlp") { input ->
                tmp.outputStream().use { out ->
                    val b = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        size += n
                        check(size <= 32L * 1024 * 1024)
                        out.write(b,0,n)
                    }
                    out.fd.sync()
                }
            }
            check("sha256:" + digest(tmp) == expected) { "Контрольная сумма yt-dlp не совпала" }
            tmp.setExecutable(true, false)
            synchronized(YTPlayerApplication.engineProcessLock) {
                try {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
            return "Установлен yt-dlp $tag"
        } finally { tmp.delete() }
    }
}
