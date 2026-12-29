package com.pontropy.ytplayer.data

import android.content.Context
import com.pontropy.ytplayer.YTPlayerApplication
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class FollowedList(val name:String, val url:String, val seen:Set<String>,
    val id:String = UUID.randomUUID().toString())

internal object SmartLists {
    private val lock = Mutex()
    private fun prefs(c: Context) = c.getSharedPreferences("smart_music_v1", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("update",false)
    fun status(c: Context) = prefs(c).getString("report",null).orEmpty()
    fun all(c: Context) = runCatching {
        Json.decodeFromString<List<FollowedList>>(prefs(c).getString("lists",null) ?: "[]")
    }.getOrDefault(emptyList())

    fun configure(c: Context, settings: AppSettings, enabled: Boolean) {
        prefs(c).edit().putBoolean("update", enabled).apply()
        SubscriptionSyncScheduler.syncSchedule(c,settings)
    }
    fun canWatch(url: String): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme == "https" && uri.userInfo == null &&
            listOf("youtube.com","youtu.be","soundcloud.com","spotify.com").any { host == it || host.endsWith("." + it) } &&
            !Regex("""(?i)[?&](sig|signature|token|key|auth|access_token|secret_token)=""").containsMatchIn(url)
    }

    @Synchronized fun set(c: Context, settings: AppSettings, url:String, list:FollowedList?) {
        val saved = all(c).filterNot { it.url == url }.toMutableList()
        if (list != null && canWatch(url)) saved.add(list)
        prefs(c).edit().putString("lists",Json.encodeToString(saved)).apply()
        SubscriptionSyncScheduler.syncSchedule(c,settings)
    }
    fun key(t:PlaylistTrackEntry) = t.id.ifBlank { MediaKeyNormalizer.extractCanonicalMediaKey(t.url, t.title, t.artist) }
    fun fresh(list:FollowedList, entries:List<PlaylistTrackEntry>) = entries.distinctBy(::key)
        .filter { key(it).isNotBlank() && key(it) !in list.seen && UrlValidator.isValidHttpUrl(it.url) }

    @Synchronized private fun mark(c: Context, id:String, done:Set<String>) {
        val next = all(c).map { if (it.id==id) it.copy(seen=it.seen+done) else it }
        prefs(c).edit().putString("lists",Json.encodeToString(next)).apply()
    }

    suspend fun sync(app:YTPlayerApplication, background:Boolean, foreground:suspend (String)->Unit = {}):String =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val settings = app.settingsRepository.settingsFlow.first()
                val dc = app.downloadController
                var count = 0
                var failed = 0
                var engine = ""
                if (background && enabled(app) && dc.queue.value.none { it.status in listOf(QueueItemStatus.DOWNLOADING,QueueItemStatus.PENDING) }
                    && System.currentTimeMillis() - prefs(app).getLong("last",0L) >= 86400000L && app.ensureEngineReady()) {
                    engine = dc.updateYtDlp().fold({ prefs(app).edit().putLong("last",System.currentTimeMillis()).apply(); it },
                        { "Не удалось обновить yt-dlp" })
                }
                for (sub in all(app)) {
                    if (!canWatch(sub.url)) continue
                    val tracks = try { dc.inspectPlaylist(sub.url) { app.ensureEngineReady() }.second }
                        catch (e:CancellationException) { throw e } catch (_:Exception) { failed++; continue }
                    val delta = fresh(sub,tracks)
                    if (delta.isEmpty() || all(app).none { it.id==sub.id }) continue
                    val ready = delta.filterNot { t -> dc.queue.value.any { q -> q.url==t.url && q.status==QueueItemStatus.ERROR } }
                    if (ready.isNotEmpty()) {
                        foreground("Новые треки · " + ready.size)
                        val specs = ready.map { t -> PendingDownloadSpec(t.url, settings.defaultMusicPreset, AudioLanguages.ORIGINAL,
                            t.title, t.artist, t.album,t.thumbnailUrl,t.durationSeconds, metadataLocked=UrlValidator.isSpotifyUrl(t.url)) }
                        count += dc.enqueueSpecs(specs, startForegroundService = !background) { app.ensureEngineReady() }
                        dc.awaitIdleQueue()
                    }
                    val doneUrls = dc.queue.value.filter { it.section==AppSection.MUSIC && it.status in
                        listOf(QueueItemStatus.DONE, QueueItemStatus.EXPORT_FAILED) }.map { it.url }.toSet()
                    val library = app.historyRepository.entries.value.filter { java.io.File(it.filePath).isFile }.map { it.mediaKey }.toSet()
                    val done = delta.filter { it.url in doneUrls || MediaKeyNormalizer.extractCanonicalMediaKey(it.url, it.title, it.artist) in library }
                    failed += delta.size - done.size
                    mark(app,sub.id,done.map(::key).toSet())
                }
                val report = listOf("Добавлено $count · ошибок $failed",engine).filter { it.isNotBlank() }.joinToString(" · ")
                prefs(app).edit().putString("report",report).apply()
                report
            }
        }
}
