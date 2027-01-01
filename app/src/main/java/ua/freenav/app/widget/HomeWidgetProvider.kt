package ua.freenav.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import ua.freenav.app.MainActivity
import ua.freenav.app.R

/** Home screen widget: one tap opens the app and starts a route to the saved place "Дім". */
class HomeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) appWidgetManager.updateAppWidget(id, views(context))
    }

    companion object {
        const val ACTION_NAV_HOME = "ua.freenav.app.action.NAV_HOME"

        fun views(context: Context): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.widget_freenav)
            val home = Intent(context, MainActivity::class.java).apply {
                action = ACTION_NAV_HOME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            rv.setOnClickPendingIntent(
                R.id.widget_home,
                PendingIntent.getActivity(
                    context, 1, home,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            val open = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            rv.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, 2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            return rv
        }
    }
}
