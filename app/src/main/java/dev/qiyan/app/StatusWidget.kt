package dev.qiyan.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews

class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context)
    }

    companion object {
        fun render(c: Context) {
            val manager = AppWidgetManager.getInstance(c) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(c, StatusWidget::class.java))
            if (ids.isEmpty()) return
            val client = (c.applicationContext as QiYanApp).current
            val summary =
                when {
                    client == null || client.link == Link.Setup || client.alerts.locked ->
                        "Open conversations"
                    !client.online -> "Connecting…"
                    else -> {
                        val sessions = client.sessions
                        val busy = sessions.count { it.status == "working" }
                        val waiting = sessions.count { it.status == "waiting" }
                        "$busy working  ·  $waiting waiting"
                    }
                }
            val views = RemoteViews(c.packageName, R.layout.status_widget)
            views.setTextViewText(R.id.summary, summary)
            views.setOnClickPendingIntent(R.id.widget, openChat(c, null))
            manager.updateAppWidget(ids, views)
        }
    }
}
