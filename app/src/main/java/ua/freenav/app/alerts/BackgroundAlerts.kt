package ua.freenav.app.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ua.freenav.app.BuildConfig
import ua.freenav.app.MainActivity
import ua.freenav.app.R
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Checks alerts.in.ua in the background while the app is closed.
 * An AlarmManager alarm calls AlertReceiver about every 15 minutes. The receiver
 * finds the user's district by a fresh position (network first, GPS only as a
 * fallback, or the last known fix if it is recent) and posts a sound
 * notification when an air raid or missile alert starts in that district.
 */
object BackgroundAlerts {
    const val PREFS = "freenav"
    const val KEY_ENABLED = "background_alerts_enabled"
    private const val LOG_TAG = "FreeNavAlerts"
    private const val KEY_LAST = "background_alerts_last_key"
    // Emulator tests only (debug builds): saved test report and first-check delay.
    private const val KEY_TEST_REPORT = "background_alerts_test_report"
    private const val KEY_TEST_DELAY = "background_alerts_test_delay_ms"
    private const val ACTION_CHECK = "ua.freenav.app.action.CHECK_ALERTS"
    private const val INTERVAL_MS = 15 * 60_000L
    private const val NETWORK_TIMEOUT_MS = 4000L
    private const val GPS_TIMEOUT_MS = 4000L
    // For the district a network fix with an error up to 2 km is enough.
    private const val NETWORK_MAX_ACCURACY_M = 2000f
    private const val GPS_MAX_ACCURACY_M = 200f
    private const val REQUEST_ALARM = 4201
    private const val REQUEST_OPEN = 4202
    private const val NOTIFICATION_ID = 4203
    private const val CHANNEL_ID = "alerts"

    @Volatile
    private var index: DistrictIndex? = null

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    /**
     * True when the app may show alert notifications: notifications are on for the app
     * and the "Тривоги" channel is not blocked by the user (all Android versions).
     * The channel does not exist until the first alert, so a missing channel is allowed.
     */
    fun notificationsEnabled(context: Context): Boolean {
        val app = context.applicationContext
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return false
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(CHANNEL_ID) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Creates the alert channel if it is missing. */
    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID, "Тривоги", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Повітряна та ракетна тривога у вашому районі"
            enableVibration(true)
            setSound(
                Settings.System.DEFAULT_NOTIFICATION_URI,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
        nm.createNotificationChannel(channel)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_LAST, "")
            .apply()
        if (enabled) {
            schedule(app, System.currentTimeMillis() + firstDelayMs(app))
        } else {
            cancelAlarm(app)
            NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
        }
    }

    /** Sets the alarm again after a reboot or an app update. */
    fun rescheduleIfEnabled(context: Context) {
        val app = context.applicationContext
        if (isEnabled(app)) schedule(app, System.currentTimeMillis() + firstDelayMs(app)) else cancelAlarm(app)
    }

    private fun alarmIntent(context: Context): PendingIntent {
        val intent = Intent(context, AlertReceiver::class.java).setAction(ACTION_CHECK)
        return PendingIntent.getBroadcast(
            context, REQUEST_ALARM, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun schedule(context: Context, atMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarmIntent(context))
        } catch (_: SecurityException) {
        }
    }

    private fun cancelAlarm(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(alarmIntent(context))
    }

    /** Runs one check. Called from AlertReceiver on a worker thread. */
    fun runCheck(
        context: Context,
        fetchMarkdown: () -> String = { testReport(context) ?: AlertApi.fetch(timeoutMs = 6000) },
    ) {
        val app = context.applicationContext
        if (!isEnabled(app)) return
        // Set the next alarm first, so a slow position or network does not stop the checks.
        schedule(app, System.currentTimeMillis() + INTERVAL_MS)
        try {
            // Check the server first: with no internet there is no reason to ask for a position.
            val markdown = fetchMarkdown()
            val alerts = SitrepParser.parse(markdown)
            val idx = districtIndex(app) ?: run {
                if (BuildConfig.DEBUG) Log.w(LOG_TAG, "check: no district index")
                return
            }
            val pos = freshPoint(app) ?: lastKnownPoint(app) ?: run {
                if (BuildConfig.DEBUG) Log.w(LOG_TAG, "check: no position")
                return
            }
            val raion = idx.find(pos.first, pos.second) ?: run {
                if (BuildConfig.DEBUG) Log.w(LOG_TAG, "check: no district for $pos")
                return
            }
            val item = AlertMatcher.match(listOf(raion), alerts).firstOrNull()
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastKey = prefs.getString(KEY_LAST, "").orEmpty()
            if (item == null) {
                if (lastKey.isNotEmpty()) {
                    prefs.edit().putString(KEY_LAST, "").apply()
                    NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
                }
                return
            }
            if (!AlertNotify.shouldNotify(item, lastKey)) return
            if (!notificationsEnabled(app)) {
                if (BuildConfig.DEBUG) Log.w(LOG_TAG, "check: notifications are off")
                return
            }
            notify(app, item)
            prefs.edit().putString(KEY_LAST, AlertNotify.key(item)).apply()
            if (BuildConfig.DEBUG) Log.i(LOG_TAG, "check: notified ${AlertNotify.key(item)}")
        } catch (e: Exception) {
            // No network or a bad answer: the next alarm tries again.
            if (BuildConfig.DEBUG) Log.w(LOG_TAG, "check failed: ${e.message}")
        }
    }

    /** Emulator tests only (debug builds): a saved report replaces the server answer. */
    private fun testReport(context: Context): String? {
        if (!BuildConfig.DEBUG) return null
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TEST_REPORT, null)
    }

    /** Delay before the first check; emulator tests (debug builds) can make it longer. */
    private fun firstDelayMs(context: Context): Long {
        if (!BuildConfig.DEBUG) return 2000L
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_TEST_DELAY, 2000L)
        return saved.coerceIn(2000L, 120_000L)
    }

    private fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /**
     * Gets a fresh position. Asks the network provider first (Wi-Fi and cells);
     * GPS runs only when the network gave nothing, to save battery.
     * In the background this needs the "Allow all the time" location permission;
     * without it the system gives no fix and the caller uses the last known one.
     */
    private fun freshPoint(context: Context): Pair<Double, Double>? {
        // In the background the system gives fixes only with the "Allow all the time"
        // permission. Without it the provider call would wait for a timeout in vain.
        if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return null
        return requestPoint(
            context, LocationManager.NETWORK_PROVIDER,
            NETWORK_MAX_ACCURACY_M, NETWORK_TIMEOUT_MS
        ) ?: requestPoint(
            context, LocationManager.GPS_PROVIDER,
            GPS_MAX_ACCURACY_M, GPS_TIMEOUT_MS
        )
    }

    /** Asks one provider for a fix that is accurate enough, or returns null on timeout. */
    @SuppressLint("MissingPermission")
    private fun requestPoint(
        context: Context, provider: String, maxAccuracyM: Float, timeoutMs: Long
    ): Pair<Double, Double>? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val queue = LinkedBlockingQueue<Location>()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                queue.offer(location)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

            override fun onProviderEnabled(provider: String) {}

            override fun onProviderDisabled(provider: String) {}
        }
        try {
            lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
        } catch (_: Exception) {
            return null
        }
        var result: Pair<Double, Double>? = null
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        try {
            while (true) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) break
                val loc = queue.poll(left, TimeUnit.MILLISECONDS) ?: break
                if (loc.hasAccuracy() && loc.accuracy > maxAccuracyM) continue
                result = loc.latitude to loc.longitude
                break
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            try {
                lm.removeUpdates(listener)
            } catch (_: Exception) {
            }
        }
        return result
    }

    /** The newest fix from any provider, if it is not too old. */
    @SuppressLint("MissingPermission")
    private fun lastKnownPoint(context: Context): Pair<Double, Double>? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        for (provider in lm.getProviders(true)) {
            val loc = try {
                lm.getLastKnownLocation(provider)
            } catch (_: Exception) {
                null
            } ?: continue
            if (best == null || loc.time > best.time) best = loc
        }
        val loc = best ?: return null
        if (!AlertNotify.isFresh(System.currentTimeMillis() - loc.time)) return null
        return loc.latitude to loc.longitude
    }

    private fun districtIndex(context: Context): DistrictIndex? {
        index?.let { return it }
        return try {
            DistrictIndex.load(context).also { index = it }
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun notify(context: Context, item: RouteAlertItem) {
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, REQUEST_OPEN, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = AlertNotify.text(item)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle(AlertNotify.title(item.level))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }
}

private val WORKER = Executors.newSingleThreadExecutor()

/** Alarm callback: runs one background alert check. */
class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        WORKER.execute {
            try {
                BackgroundAlerts.runCheck(app)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Sets the alert alarm again after the phone restarts or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BuildConfig.DEBUG && intent.action == "ua.freenav.app.action.TEST_ENABLE_ALERTS") {
            // Emulator tests only (debug builds): turn alerts on without the UI.
            BackgroundAlerts.setEnabled(context.applicationContext, true)
            return
        }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            BackgroundAlerts.rescheduleIfEnabled(context.applicationContext)
        }
    }
}
