package dev.qiyan.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews

class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // A new or restored widget needs its first RemoteViews even if the text is unchanged.
        installed = true
        lastSummary = null
        render(context)
    }

    override fun onDisabled(context: Context) {
        installed = false
        lastSummary = null
    }

    companion object {
        private var installed: Boolean? = null
        private var lastSummary: String? = null

        fun render(c: Context) {
            if (installed == false) return
            val client = (c.applicationContext as QiYanApp).current
            val summary =
                when {
                    client == null ||
                        client.link == Link.Setup ||
                        client.alerts.locked ||
                        !c.hosts.needsConnection -> "Open conversations"
                    !client.online -> "Connecting…"
                    else -> {
                        val sessions = client.sessions
                        val busy = sessions.count { it.status == "working" }
                        val waiting = sessions.count { it.status == "waiting" }
                        "$busy working  ·  $waiting waiting"
                    }
                }
            if (summary == lastSummary) return
            val manager = AppWidgetManager.getInstance(c) ?: return
            val provider = ComponentName(c, StatusWidget::class.java)
            if (installed == null) {
                installed = manager.getAppWidgetIds(provider).isNotEmpty()
                if (installed == false) return
            }
            val views = RemoteViews(c.packageName, R.layout.status_widget)
            views.setTextViewText(R.id.summary, summary)
            views.setOnClickPendingIntent(R.id.widget, openChat(c, null))
            manager.updateAppWidget(provider, views)
            lastSummary = summary
        }
    }
}
