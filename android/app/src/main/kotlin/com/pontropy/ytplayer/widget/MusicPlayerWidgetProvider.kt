package com.pontropy.ytplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.pontropy.ytplayer.MainActivity
import com.pontropy.ytplayer.R
import com.pontropy.ytplayer.YTPlayerApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Nothing OS styled Home Screen Mini-Player AppWidget (2.3 / v0.7.0).
 */
class MusicPlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val app = context.applicationContext as? YTPlayerApplication
        if (app == null) {
            for (widgetId in appWidgetIds) {
                appWidgetManager.updateAppWidget(
                    widgetId,
                    buildRemoteViews(
                        context = context,
                        title = "Трек не выбран",
                        artist = "Откройте медиатеку YT Downloader",
                        activeLyric = "",
                        isPlaying = false,
                        widgetTheme = "dark",
                    ),
                )
            }
            return
        }
        val pendingResult = goAsync()
        app.appScope.launch(Dispatchers.IO) {
            try {
                val st = app.playerController.state.value
                val activeLine = if (st.lyricsSynced && st.subtitleCues.isNotEmpty()) {
                    val pos = app.playerController.positionMsFlow.value
                    val idx = com.pontropy.ytplayer.data.SubtitleParser.findActiveCueIndex(st.subtitleCues, pos)
                    if (idx in st.subtitleCues.indices) st.subtitleCues[idx].text else ""
                } else {
                    ""
                }
                val widgetTheme = runCatching {
                    app.settingsRepository.settingsFlow.first().widgetTheme
                }.getOrDefault("dark")
                val cur = st.currentEntry
                val views = buildRemoteViews(
                    context = context,
                    title = cur?.title ?: "Трек не выбран",
                    artist = cur?.artist ?: "Откройте медиатеку YT Downloader",
                    activeLyric = activeLine,
                    isPlaying = st.isPlaying,
                    thumbnailUrl = cur?.thumbnailUrl,
                    filePath = cur?.filePath,
                    widgetTheme = widgetTheme,
                )
                for (widgetId in appWidgetIds) {
                    appWidgetManager.updateAppWidget(widgetId, views)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val app = context.applicationContext as? YTPlayerApplication ?: return
        if (action !in setOf(ACTION_TOGGLE_PLAY, ACTION_NEXT, ACTION_PREV)) return
        val pendingResult = goAsync()
        app.appScope.launch(Dispatchers.IO) {
            try {
                val hasCurrent = app.playerController.state.value.currentEntry != null
                if (!hasCurrent) {
                    val resumed = resumeLastPlayedEntry(app, action)
                    if (!resumed && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                        withContext(Dispatchers.Main) { launchApp(context) }
                    }
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    when (action) {
                        ACTION_TOGGLE_PLAY -> app.playerController.togglePlayPause()
                        ACTION_NEXT -> app.playerController.skipNext()
                        ACTION_PREV -> app.playerController.skipPrevious()
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun resumeLastPlayedEntry(app: YTPlayerApplication, action: String): Boolean {
        val entries = app.libraryRepository.entries.value.filter { it.isAudioOnly }
        if (entries.isEmpty()) return false
        val lastId = runCatching {
            app.settingsRepository.settingsFlow.first().lastPlayedEntryId
        }.getOrNull()
        val curIdx = lastId?.let { id -> entries.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
        val idx = when {
            curIdx == null -> 0
            action == ACTION_NEXT -> (curIdx + 1) % entries.size
            action == ACTION_PREV -> (curIdx - 1 + entries.size) % entries.size
            else -> curIdx
        }
        app.playerController.awaitPlayPlaylist(entries, idx)
        return true
    }

    private fun launchApp(context: Context) {
        val launch = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_FULL_PLAYER, true)
        }
        runCatching { context.startActivity(launch) }
    }

    companion object {
        const val ACTION_TOGGLE_PLAY = "com.pontropy.ytplayer.widget.ACTION_TOGGLE_PLAY"
        const val ACTION_NEXT = "com.pontropy.ytplayer.widget.ACTION_NEXT"
        const val ACTION_PREV = "com.pontropy.ytplayer.widget.ACTION_PREV"

        fun updateAllWidgets(
            context: Context,
            title: String,
            artist: String,
            activeLyric: String,
            isPlaying: Boolean,
            thumbnailUrl: String? = null,
            filePath: String? = null,
            widgetTheme: String = "dark",
        ) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(context, MusicPlayerWidgetProvider::class.java))
                if (ids == null || ids.isEmpty()) return
                val views = buildRemoteViews(
                    context = context,
                    title = title,
                    artist = artist,
                    activeLyric = activeLyric,
                    isPlaying = isPlaying,
                    thumbnailUrl = thumbnailUrl,
                    filePath = filePath,
                    widgetTheme = widgetTheme,
                )
                for (id in ids) {
                    mgr.updateAppWidget(id, views)
                }
            }
        }

        private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
            val intent = Intent(context, MusicPlayerWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private data class CoverCache(
            val sig: String,
            val bitmap: Bitmap?,
        )

        private val coverCacheLock = Any()

        @Volatile
        private var coverCache: CoverCache? = null

        private fun loadCoverBitmap(thumbnailUrl: String?, filePath: String?): Bitmap? {
            if (thumbnailUrl.isNullOrBlank() && filePath.isNullOrBlank()) return null
            val sig = "${thumbnailUrl.orEmpty()}|${filePath.orEmpty()}"
            coverCache?.takeIf { it.sig == sig }?.let { return it.bitmap }
            val loaded = decodeCoverBitmapUncached(thumbnailUrl, filePath)
            synchronized(coverCacheLock) {
                coverCache?.takeIf { it.sig == sig }?.let { return it.bitmap }
                coverCache = CoverCache(sig, loaded)
            }
            return loaded
        }

        private fun decodeCoverBitmapUncached(thumbnailUrl: String?, filePath: String?): Bitmap? {
            if (!thumbnailUrl.isNullOrBlank() && thumbnailUrl.startsWith("file://", ignoreCase = true)) {
                val path = runCatching { Uri.parse(thumbnailUrl).path }.getOrNull()
                if (!path.isNullOrBlank() && File(path).isFile) {
                    decodeSampledBitmap(File(path))?.let { return it }
                }
            }
            if (!filePath.isNullOrBlank() && File(filePath).isFile) {
                val pic = runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(filePath)
                        mmr.embeddedPicture
                    } finally {
                        runCatching { mmr.release() }
                    }
                }.getOrNull()
                if (pic != null && pic.isNotEmpty()) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(pic, 0, pic.size, bounds)
                    var sample = 1
                    while ((bounds.outWidth / sample) > 160 || (bounds.outHeight / sample) > 160) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    return BitmapFactory.decodeByteArray(pic, 0, pic.size, opts)
                }
            }
            return null
        }

        private fun decodeSampledBitmap(file: File): Bitmap? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while ((bounds.outWidth / sample) > 160 || (bounds.outHeight / sample) > 160) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()

        private fun buildRemoteViews(
            context: Context,
            title: String,
            artist: String,
            activeLyric: String,
            isPlaying: Boolean,
            thumbnailUrl: String? = null,
            filePath: String? = null,
            widgetTheme: String = "dark",
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_music_player)
            val isLight = widgetTheme == "light"
            views.setInt(
                R.id.widget_root,
                "setBackgroundResource",
                if (isLight) R.drawable.widget_bg_light else R.drawable.widget_bg_nothing,
            )
            views.setTextColor(R.id.widget_title, if (isLight) Color.parseColor("#141519") else Color.WHITE)
            views.setTextColor(R.id.widget_subtitle, if (isLight) Color.parseColor("#4F525C") else Color.parseColor("#B0B0BC"))
            views.setTextColor(R.id.widget_badge, if (isLight) Color.parseColor("#5F6370") else Color.parseColor("#9A9AA6"))
            views.setTextColor(R.id.widget_lyric, if (isLight) Color.parseColor("#C62828") else Color.parseColor("#FF7A7A"))
            val iconColor = if (isLight) Color.parseColor("#141519") else Color.WHITE
            views.setInt(R.id.widget_btn_prev, "setColorFilter", iconColor)
            views.setInt(R.id.widget_btn_next, "setColorFilter", iconColor)

            views.setTextViewText(R.id.widget_title, title.ifBlank { "Трек не выбран" })
            views.setTextViewText(R.id.widget_subtitle, artist.ifBlank { "YT Downloader" })
            if (activeLyric.isNotBlank()) {
                views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                views.setTextViewText(R.id.widget_lyric, activeLyric)
            } else {
                views.setViewVisibility(R.id.widget_lyric, View.GONE)
            }
            views.setImageViewResource(
                R.id.widget_btn_play,
                if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            )

            val coverBmp = loadCoverBitmap(thumbnailUrl, filePath)
            if (coverBmp != null) {
                views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
                views.setImageViewBitmap(R.id.widget_cover, coverBmp)
            } else {
                views.setImageViewResource(R.id.widget_cover, R.drawable.ic_launcher_foreground)
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_FULL_PLAYER, true)
            }
            val openAppPi = PendingIntent.getActivity(
                context,
                100,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPi)
            views.setOnClickPendingIntent(R.id.widget_btn_prev, actionPendingIntent(context, ACTION_PREV, 101))
            views.setOnClickPendingIntent(R.id.widget_btn_play, actionPendingIntent(context, ACTION_TOGGLE_PLAY, 102))
            views.setOnClickPendingIntent(R.id.widget_btn_next, actionPendingIntent(context, ACTION_NEXT, 103))
            return views
        }
    }
}
