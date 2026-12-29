package com.pontropy.ytplayer.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pontropy.ytplayer.MainActivity
import com.pontropy.ytplayer.R
import com.pontropy.ytplayer.YTPlayerApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class SubscriptionCheckSummary(
    val checkedChannels: Int,
    val newVideosCount: Int,
    val autoEnqueuedCount: Int,
    val channelNames: List<String>,
    val failedChannels: Int = 0,
)

object SubscriptionSyncScheduler {
    private const val PERIODIC_WORK_NAME = "yt_subs_periodic_sync"

    fun syncSchedule(context: Context, settings: AppSettings) {
        val wm = WorkManager.getInstance(context)
        if ((!settings.autoCheckSubscriptions || settings.subscribedChannels.isEmpty()) &&
            !SmartLists.enabled(context) && SmartLists.all(context).isEmpty()) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val netType = if (settings.autoCheckWifiOnly) {
            NetworkType.UNMETERED
        } else {
            NetworkType.CONNECTED
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(netType)
            .build()
        val request = PeriodicWorkRequestBuilder<ChannelSubscriptionWorker>(
            settings.autoCheckIntervalHours.toLong().coerceAtLeast(12L),
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}

class ChannelSubscriptionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? YTPlayerApplication ?: return Result.failure()
        return try {
            if (SmartLists.enabled(app) || SmartLists.all(app).isNotEmpty()) {
                SmartLists.sync(app, true) { title ->
                    try {
                        setForeground(createWorkerForegroundInfo(title))
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    }
                }
            }
            if (!app.settingsRepository.settingsFlow.first().autoCheckSubscriptions) return Result.success()
            val summary = runSubscriptionSync(
                context = applicationContext,
                app = app,
                isBackgroundWorker = true,
                promoteWorkerForeground = { title ->
                    try {
                        setForeground(createWorkerForegroundInfo(title))
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    }
                },
            )
            if (summary.checkedChannels == 0 && summary.failedChannels > 0) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    private fun createWorkerForegroundInfo(title: String): ForegroundInfo {
        ensureNotificationChannel(applicationContext)
        val notification = NotificationCompat.Builder(applicationContext, SUBS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText(title)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                SUBS_WORKER_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(SUBS_WORKER_NOTIF_ID, notification)
        }
    }

    companion object {
        private const val SUBS_CHANNEL_ID = "yt_player_subs"
        private const val SUBS_NOTIFY_ID = 4205
        private const val SUBS_WORKER_NOTIF_ID = 4206

        suspend fun runSubscriptionSync(
            context: Context,
            app: YTPlayerApplication,
            isBackgroundWorker: Boolean,
            promoteWorkerForeground: (suspend (String) -> Unit)? = null,
        ): SubscriptionCheckSummary = withContext(Dispatchers.IO) {
            val settings = app.settingsRepository.settingsFlow.first()
            val channels = settings.subscribedChannels
            if (channels.isEmpty()) {
                return@withContext SubscriptionCheckSummary(0, 0, 0, emptyList())
            }

            val foundPairs = mutableListOf<Pair<SubscribedChannel, List<SearchResultEntry>>>()
            val pendingSnapshots = mutableListOf<Triple<SubscribedChannel, ChannelProfile, String?>>()
            var checkedCount = 0
            var failedCount = 0

            channels.chunked(3).forEach { batch ->
                coroutineScope {
                    val profiles = batch.map { ch ->
                        ch to async {
                            runCatching { YoutubeApiClient.fetchChannelProfile(ch.toSearchEntry()) }.getOrNull()
                        }
                    }
                    for ((ch, def) in profiles) {
                        val profile = def.await()
                        if (profile == null) {
                            failedCount++
                            continue
                        }
                        checkedCount++
                        val latest = profile.latestVideos
                        val newestId = latest.firstOrNull()?.id
                        app.settingsRepository.updateChannelSnapshot(
                            channelId = ch.channelId,
                            lastSeenVideoId = null,
                            bannerUrl = profile.bannerUrl,
                            avatarUrl = profile.avatarUrl,
                            subscriberCountText = profile.subscriberCountText,
                        )
                        app.downloadController.cacheFetchedChannelProfile(profile)
                        val newItems = SubscriptionDiff.findNewVideosSince(
                            latestVideos = latest,
                            lastSeenVideoId = ch.lastSeenVideoId,
                            maxItems = if (latest.any { it.id==ch.lastSeenVideoId }) latest.size else 3,
                        )
                        pendingSnapshots.add(Triple(ch, profile, newestId))
                        if (newItems.isNotEmpty()) {
                            foundPairs.add(ch to newItems)
                        }
                    }
                }
            }

            suspend fun persistLastSeenSnapshots(failedUrls: Set<String> = emptySet()) {
                val urlsByChannel = foundPairs.associate { (ch, items) ->
                    ch.channelId to items.map { it.url }.toSet()
                }
                pendingSnapshots.forEach { (ch, profile, newestId) ->
                    val chUrls = urlsByChannel[ch.channelId].orEmpty()
                    val hasFailedAuto = (settings.autoDownloadSubscriptions || ch.autoDownloadNew) &&
                        chUrls.any { it in failedUrls }
                    if (!hasFailedAuto && newestId != null) {
                        app.settingsRepository.updateChannelSnapshot(
                            channelId = ch.channelId,
                            lastSeenVideoId = newestId,
                            bannerUrl = profile.bannerUrl,
                            avatarUrl = profile.avatarUrl,
                            subscriberCountText = profile.subscriberCountText,
                        )
                    }
                }
            }

            val totalNew = foundPairs.sumOf { it.second.size }
            if (totalNew > 0) {
                val names = foundPairs.map { it.first.title }.distinct()
                val specs = buildList {
                    foundPairs.forEach { (ch, items) ->
                        if (settings.autoDownloadSubscriptions || ch.autoDownloadNew) {
                            items.forEach { video ->
                                add(
                                    PendingDownloadSpec(
                                        url = video.url,
                                        preset = settings.defaultVideoPreset,
                                        audioCode = settings.videoAudioCode,
                                        title = video.title,
                                        artist = ch.title,
                                        thumbnailUrl = video.thumbnailUrl,
                                        durationSeconds = video.durationSeconds,
                                        downloadSubtitles = settings.downloadSubtitles,
                                        sponsorBlock = settings.sponsorBlockEnabled,
                                    )
                                )
                            }
                        }
                    }
                }

                showNewVideosNotification(context, foundPairs, specs.size)

                if (specs.isNotEmpty()) {
                    if (isBackgroundWorker) {
                        promoteWorkerForeground?.invoke("Скачиваем ${specs.size} новых видео из подписок")
                    }
                    val enqueuedUrls = specs.map { it.url }.toSet()
                    app.downloadController.enqueueSpecs(
                        specs = specs,
                        startForegroundService = !isBackgroundWorker,
                    ) { app.ensureEngineReady() }
                    val computeUnresolved: () -> Set<String> = {
                        val queueSnapshot = app.downloadController.queue.value
                        val resolvedByHistory = enqueuedUrls.filter { url ->
                            val mkey = MediaKeyNormalizer.extractCanonicalMediaKey(url)
                            app.historyRepository.entries.value.any {
                                it.mediaKey == mkey && it.filePath.isNotBlank() && java.io.File(it.filePath).isFile
                            }
                        }.toSet()
                        val resolvedByQueue = queueSnapshot
                            .filter {
                                it.url in enqueuedUrls &&
                                    (it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.EXPORT_FAILED)
                            }
                            .map { it.url }
                            .toSet()
                        enqueuedUrls - resolvedByQueue - resolvedByHistory
                    }
                    if (isBackgroundWorker) {
                        app.downloadController.awaitIdleQueue()
                        persistLastSeenSnapshots(computeUnresolved())
                    } else {
                        persistLastSeenSnapshots(enqueuedUrls)
                        app.appScope.launch(Dispatchers.IO) {
                            app.downloadController.awaitIdleQueue()
                            persistLastSeenSnapshots(computeUnresolved())
                        }
                    }
                } else {
                    persistLastSeenSnapshots()
                }

                return@withContext SubscriptionCheckSummary(
                    checkedChannels = checkedCount,
                    newVideosCount = totalNew,
                    autoEnqueuedCount = specs.size,
                    channelNames = names,
                    failedChannels = failedCount,
                )
            }

            persistLastSeenSnapshots()

            SubscriptionCheckSummary(
                checkedChannels = checkedCount,
                newVideosCount = 0,
                autoEnqueuedCount = 0,
                channelNames = emptyList(),
                failedChannels = failedCount,
            )
        }

        private fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                val ch = NotificationChannel(
                    SUBS_CHANNEL_ID,
                    "Новые видео подписок",
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
                nm.createNotificationChannel(ch)
            }
        }

        private fun showNewVideosNotification(
            context: Context,
            found: List<Pair<SubscribedChannel, List<SearchResultEntry>>>,
            autoDownloadCount: Int,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            ensureNotificationChannel(context)
            val total = found.sumOf { it.second.size }
            val firstPair = found.first()
            val title = if (total == 1) {
                "Новое видео: ${firstPair.first.title}"
            } else {
                "Новых видео у подписок: $total"
            }
            val body = if (total == 1) {
                firstPair.second.first().title
            } else {
                val channelsStr = found.joinToString(", ") { "${it.first.title} (${it.second.size})" }
                if (autoDownloadCount > 0) "$channelsStr • ставим на скачивание" else channelsStr
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                SUBS_NOTIFY_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(context, SUBS_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .build()

            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(SUBS_NOTIFY_ID, notification)
        }
    }
}
