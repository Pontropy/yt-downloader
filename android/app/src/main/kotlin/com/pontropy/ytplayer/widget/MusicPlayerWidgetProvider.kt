package com.pontropy.ytplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.pontropy.ytplayer.MainActivity
import com.pontropy.ytplayer.R
import com.pontropy.ytplayer.YTPlayerApplication

/**
 * Nothing OS styled Home Screen Mini-Player AppWidget (2.3).
 */
class MusicPlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val app = context.applicationContext as? YTPlayerApplication
        val st = app?.playerController?.state?.value
        val activeLine = if (st != null && st.subtitleCues.isNotEmpty()) {
            val pos = app.playerController.positionMsFlow.value
            val idx = com.pontropy.ytplayer.data.SubtitleParser.findActiveCueIndex(st.subtitleCues, pos)
            if (idx in st.subtitleCues.indices) st.subtitleCues[idx].text else ""
        } else {
            ""
        }
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(
                widgetId,
                buildRemoteViews(
                    context = context,
                    title = st?.currentEntry?.title ?: "Трек не выбран",
                    artist = st?.currentEntry?.artist ?: "Откройте медиатеку YT Downloader",
                    activeLyric = activeLine,
                    isPlaying = st?.isPlaying == true,
                ),
            )
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val app = context.applicationContext as? YTPlayerApplication ?: return
        when (action) {
            ACTION_TOGGLE_PLAY -> {
                if (app.playerController.state.value.currentEntry == null) {
                    launchApp(context)
                } else {
                    app.playerController.togglePlayPause()
                }
            }
            ACTION_NEXT -> {
                if (app.playerController.state.value.currentEntry == null) {
                    launchApp(context)
                } else {
                    app.playerController.skipNext()
                }
            }
            ACTION_PREV -> {
                if (app.playerController.state.value.currentEntry == null) {
                    launchApp(context)
                } else {
                    app.playerController.skipPrevious()
                }
            }
        }
    }

    private fun launchApp(context: Context) {
        val launch = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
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
        ) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(context, MusicPlayerWidgetProvider::class.java))
                if (ids == null || ids.isEmpty()) return
                val views = buildRemoteViews(context, title, artist, activeLyric, isPlaying)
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

        private fun buildRemoteViews(
            context: Context,
            title: String,
            artist: String,
            activeLyric: String,
            isPlaying: Boolean,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_music_player)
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

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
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
