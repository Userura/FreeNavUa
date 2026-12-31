package ua.freenav.app

import android.app.NotificationManager
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import ua.freenav.app.alerts.BackgroundAlerts
import java.io.ByteArrayOutputStream
import java.util.regex.Pattern

/**
 * Emulator checks for background air alerts on the debug build:
 * 1. a denied notification permission shows the hint with a settings button,
 * 2. a new alert posts a system notification on the HIGH channel,
 * 3. the "Тривоги" channel turned off shows the same hint,
 * 4. the AlarmManager alarm itself starts the check with the app closed.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class BackgroundAlertEmulatorTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val nm: NotificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val prefs
        get() = context.getSharedPreferences(BackgroundAlerts.PREFS, Context.MODE_PRIVATE)

    /** Kyiv is a whole oblast in the district index, so the report is short and stable. */
    private val airAlertReport = """
        ## 3. CURRENT WARNING STATUS

        **Kyiv (Київ)** — air raid alert in effect since 12:35. Alert level: yellow (drone level).
    """.trimIndent()

    @Before
    fun cleanState() {
        nm.cancel(NOTIFICATION_ID)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) nm.deleteNotificationChannel(CHANNEL_ID)
        resetAlertPrefs()
        shellOut("cmd statusbar collapse")
    }

    /**
     * Fresh install: notifications are not allowed yet, so the switch first asks
     * for the permission. After a denial the app shows its own hint.
     */
    @Test
    fun test1PermissionDeniedShowsHint() {
        // Location is granted, so the location permission prompt does not cover the app.
        grantLocation()
        try {
            openApp()
            openAppSettingsDialog()
            clickBackgroundAlertsSwitch()
            val deny = waitForPermissionDeny(20_000)
            assertTrue("notification permission dialog did not appear", deny != null)
            deny!!.click()
            waitText("Сповіщення вимкнені", 20_000)
            waitText("Відкрити налаштування", 10_000)
            assertFalse("alerts turned on without permission", alertsEnabledPref())
            Thread.sleep(1_200)
            capture("screen-alert-notif-off.png")
            clickText("Відкрити налаштування")
            waitFor(20_000, "app settings opened") {
                device.findObjects(By.pkg("com.android.settings")).isNotEmpty()
            }
            Thread.sleep(1_000)
            capture("screen-alert-notif-settings.png")
            // Back to the app and close its settings dialog for the next tests.
            device.pressBack()
            waitText("Закрити", 15_000)
            clickText("Закрити")
            waitFor(10_000, "settings closed") { !hasText("Закрити") }
        } finally {
            shellOut("cmd statusbar collapse")
            runCatching { device.pressHome() }
            resetAlertPrefs()
        }
    }

    @Test
    fun test2NewAlertPostsNotification() {
        grantLocation()
        shellOut("pm grant $PKG android.permission.POST_NOTIFICATIONS")
        addTestLocationProviders()
        try {
            enableAlertsPref()
            runAlertCheck(airAlertReport)
            val posted = waitNotification(15_000)
            assertTrue("alert notification was not posted", posted != null)
            assertEquals("Повітряна тривога", posted!!.notification.extras.getCharSequence("android.title")?.toString())
            assertEquals("Ваш район: Київ, Київ.", posted.notification.extras.getCharSequence("android.text")?.toString())
            assertEquals(CHANNEL_ID, posted.notification.channelId)
            assertEquals(
                NotificationManager.IMPORTANCE_HIGH,
                nm.getNotificationChannel(CHANNEL_ID)?.importance
            )
            shellOut("cmd statusbar expand-notifications")
            Thread.sleep(2_500)
            capture("screen-alert-notification.png")
        } finally {
            shellOut("cmd statusbar collapse")
            nm.cancel(NOTIFICATION_ID)
            removeTestLocationProviders()
            resetAlertPrefs()
        }
    }

    /** Notifications are allowed for the app, but the "Тривоги" channel is off. */
    @Test
    fun test3ChannelOffShowsHint() {
        grantLocation()
        shellOut("pm grant $PKG android.permission.POST_NOTIFICATIONS")
        addTestLocationProviders()
        var channelOff = false
        try {
            assertTrue("notifications must be on at test start", nm.areNotificationsEnabled())
            enableAlertsPref()
            runAlertCheck(airAlertReport)
            assertTrue("alert notification was not posted", waitNotification(15_000) != null)
            nm.cancel(NOTIFICATION_ID)
            // The switch must start off when the app opens for the hint check.
            resetAlertPrefs()
            setChannelEnabled(false)
            channelOff = true
            assertEquals(
                "channel was not disabled in system settings",
                NotificationManager.IMPORTANCE_NONE,
                nm.getNotificationChannel(CHANNEL_ID)?.importance
            )
            openApp()
            openAppSettingsDialog()
            clickBackgroundAlertsSwitch()
            waitText("Сповіщення вимкнені", 20_000)
            assertTrue("hint must mention the alert channel", hasTextContains("канал «Тривоги»"))
            assertFalse("alerts turned on with channel off", alertsEnabledPref())
            Thread.sleep(1_200)
            capture("screen-alert-channel-off.png")
            clickText("Закрити")
            waitFor(10_000, "hint closed") { !hasText("Сповіщення вимкнені") }
        } finally {
            if (channelOff) runCatching { setChannelEnabled(true) }
            runCatching { device.pressHome() }
            nm.cancel(NOTIFICATION_ID)
            removeTestLocationProviders()
            resetAlertPrefs()
        }
    }

    /**
     * The real alarm path: the app is closed, AlarmManager holds the alarm,
     * and AlertReceiver runs the check and posts the notification.
     */
    @Test
    fun test4AlarmFiresWithAppClosed() {
        grantLocation()
        shellOut("pm grant $PKG android.permission.POST_NOTIFICATIONS")
        addTestLocationProviders()
        val pusher = startLocationPusher()
        try {
            // The app has no open screen: go to the launcher first.
            runCatching { device.pressHome() }
            waitFor(15_000, "app closed (launcher on screen)") { !isAppResumed() }
            // Real scheduling: setEnabled puts the alarm into AlarmManager (+2 s).
            prefs.edit().putString("background_alerts_test_report", airAlertReport).commit()
            BackgroundAlerts.setEnabled(context, true)
            val alarms = String(shellOut("dumpsys alarm"))
            val alarmLines = alarms.lines().filter { it.contains(PKG) }
            android.util.Log.i("FreeNavAlerts", "alarms after enable: $alarmLines")
            assertTrue("AlarmManager has no alarm for the app", alarmLines.isNotEmpty())
            assertFalse("app must stay closed while waiting for the alarm", isAppResumed())
            val startedAt = System.currentTimeMillis()
            val posted = waitNotification(60_000)
            android.util.Log.i(
                "FreeNavAlerts", "alarm notification after ${System.currentTimeMillis() - startedAt} ms"
            )
            assertTrue("alarm did not post the alert notification", posted != null)
            assertEquals("Повітряна тривога", posted!!.notification.extras.getCharSequence("android.title")?.toString())
            assertEquals("Ваш район: Київ, Київ.", posted.notification.extras.getCharSequence("android.text")?.toString())
            assertEquals(CHANNEL_ID, posted.notification.channelId)
            waitFor(10_000, "alert key saved by the alarm check") {
                prefs.getString("background_alerts_last_key", "") == "Київ|Київ|AIR"
            }
            // The check sets the next alarm 15 minutes ahead.
            val nextAlarms = String(shellOut("dumpsys alarm")).lines().filter { it.contains(PKG) }
            android.util.Log.i("FreeNavAlerts", "alarms after check: $nextAlarms")
            assertTrue("next alarm was not scheduled", nextAlarms.isNotEmpty())
            assertFalse("app must stay closed after the alarm", isAppResumed())
            shellOut("cmd statusbar expand-notifications")
            Thread.sleep(2_500)
            capture("screen-alert-alarm-notification.png")
        } finally {
            shellOut("cmd statusbar collapse")
            runCatching { BackgroundAlerts.setEnabled(context, false) }
            runCatching { device.pressHome() }
            nm.cancel(NOTIFICATION_ID)
            pusher.interrupt()
            removeTestLocationProviders()
            resetAlertPrefs()
        }
    }

    /** True when the app's activity is in the foreground. */
    private fun isAppResumed(): Boolean =
        String(shellOut("dumpsys activity activities"))
            .lines()
            .any { it.contains("ResumedActivity") && it.contains(PKG) }

    /** Pushes the Kyiv test position in the background during the alarm check. */
    private fun startLocationPusher(): Thread {
        val t = Thread {
            while (!Thread.currentThread().isInterrupted) {
                runCatching { pushTestLocation() }
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        t.isDaemon = true
        t.start()
        return t
    }

    // ---- Alert check with a fixed report ----

    private fun enableAlertsPref() {
        prefs.edit()
            .putBoolean(BackgroundAlerts.KEY_ENABLED, true)
            .putString("background_alerts_last_key", "")
            .commit()
    }

    private fun alertsEnabledPref(): Boolean = prefs.getBoolean(BackgroundAlerts.KEY_ENABLED, false)

    private fun resetAlertPrefs() {
        prefs.edit()
            .putBoolean(BackgroundAlerts.KEY_ENABLED, false)
            .putString("background_alerts_last_key", "")
            .remove("background_alerts_test_report")
            .remove("background_alerts_test_delay_ms")
            .commit()
    }

    /**
     * Runs one background check with a fixed report. A test GPS/network provider
     * gives the position of Kyiv while the check waits for a fix.
     */
    private fun runAlertCheck(report: String) {
        var failure: Throwable? = null
        val worker = Thread {
            try {
                BackgroundAlerts.runCheck(context) { report }
            } catch (t: Throwable) {
                failure = t
            }
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 30_000
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            pushTestLocation()
            Thread.sleep(250)
        }
        worker.join(5_000)
        failure?.let { throw it }
    }

    private fun waitNotification(timeoutMs: Long): android.service.notification.StatusBarNotification? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val hit = nm.activeNotifications?.firstOrNull { it.id == NOTIFICATION_ID }
            if (hit != null) return hit
            Thread.sleep(300)
        }
        return null
    }

    private fun grantLocation() {
        shellOut("pm grant $PKG android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant $PKG android.permission.ACCESS_COARSE_LOCATION")
        shellOut("pm grant $PKG android.permission.ACCESS_BACKGROUND_LOCATION")
    }

    private fun addTestLocationProviders() {
        shellOut("appops set com.android.shell android:mock_location allow")
        for (provider in listOf("gps", "network")) {
            shellOut("cmd location providers add-test-provider $provider")
            shellOut("cmd location providers set-test-provider-enabled $provider true")
        }
    }

    private fun pushTestLocation() {
        for (provider in listOf("gps", "network")) {
            shellOut(
                "cmd location providers set-test-provider-location $provider " +
                    "--location 50.4501,30.5234 --accuracy 5"
            )
        }
    }

    private fun removeTestLocationProviders() {
        for (provider in listOf("gps", "network")) {
            runCatching { shellOut("cmd location providers set-test-provider-enabled $provider false") }
            runCatching { shellOut("cmd location providers remove-test-provider $provider") }
        }
        runCatching { shellOut("appops set com.android.shell android:mock_location default") }
    }

    // ---- System notification settings ----

    /** Opens the system channel screen and turns the "Тривоги" channel on or off. */
    private fun setChannelEnabled(enabled: Boolean) {
        shellOut(
            "am start -a android.settings.CHANNEL_NOTIFICATION_SETTINGS " +
                "--es android.provider.extra.APP_PACKAGE $PKG " +
                "--es android.provider.extra.CHANNEL_ID $CHANNEL_ID"
        )
        waitText("Тривоги", 20_000)
        Thread.sleep(1_500)
        clickMasterSwitch(enabled)
        waitFor(15_000, "channel enabled=$enabled") {
            val importance = nm.getNotificationChannel(CHANNEL_ID)?.importance ?: return@waitFor false
            if (enabled) importance != NotificationManager.IMPORTANCE_NONE
            else importance == NotificationManager.IMPORTANCE_NONE
        }
    }

    private fun switches(): List<UiObject2> {
        val list = ArrayList<UiObject2>()
        list += device.findObjects(By.checkable(true))
        list += device.findObjects(By.clazz("android.widget.Switch"))
        return list.filter { it.visibleBounds.width() > 0 }.sortedBy { it.visibleBounds.top }
    }

    /** The master switch is the top switch on the settings page. */
    private fun clickMasterSwitch(enabled: Boolean) {
        val master = switches().firstOrNull()
        if (master != null) {
            if (master.isChecked != enabled) runCatching { master.click() }
        } else {
            // Fallback: the master switch sits at the top right of the page.
            device.click(device.displayWidth - 140, device.displayHeight * 13 / 100)
        }
    }

    // ---- UI helpers ----

    private fun openApp() {
        dismissAnr()
        shellOut("am start -W -n $PKG/.MainActivity")
        waitFor(120_000, "settings button on main screen") {
            device.findObjects(By.desc("Налаштування"))
                .any { it.visibleBounds.width() > 0 }
        }
    }

    private fun openAppSettingsDialog() {
        dismissAnr()
        val settings = device.findObjects(By.desc("Налаштування"))
            .firstOrNull { it.visibleBounds.width() > 0 }
        assertTrue("settings button not found", settings != null)
        settings!!.click()
        waitText("Налаштування", 20_000)
        scrollToText("Тривоги у фоні")
    }

    /** Taps the "Тривоги у фоні" switch in the same row as its label. */
    private fun clickBackgroundAlertsSwitch() {
        scrollToText("Тривоги у фоні")
        val label = device.findObjects(By.text("Тривоги у фоні"))
            .filter { it.visibleBounds.width() > 0 }
            .minByOrNull { it.visibleBounds.top }
        assertTrue("background alerts row not found", label != null)
        val y = label!!.visibleBounds.centerY()
        val all = switches()
        // The switch of this row starts near the label; the previous row's switch is above it.
        val sw = all
            .filter { it.visibleBounds.top >= label.visibleBounds.top - 50 }
            .minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - y) }
        android.util.Log.i(
            "FreeNavAlerts",
            "alert row label=${label.visibleBounds} switches=" +
                all.joinToString { "${it.className} ${it.visibleBounds} checked=${it.isChecked}" }
        )
        if (sw == null) {
            capture("screen-alert-row.png")
            throw AssertionError("background alerts switch not found")
        }
        sw.click()
    }

    private fun hasText(text: String): Boolean = device.findObjects(By.text(text)).isNotEmpty()

    private fun hasTextContains(text: String): Boolean =
        device.findObjects(By.textContains(text)).isNotEmpty()

    private fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            dismissAnr()
            Thread.sleep(500)
        }
        throw AssertionError("Timeout waiting for: $what")
    }

    private fun waitText(text: String, timeoutMs: Long) {
        waitFor(timeoutMs, "text '$text'") { hasText(text) }
    }

    /** The "Don't allow" button of the system permission dialog, in any locale. */
    private fun waitForPermissionDeny(timeoutMs: Long): UiObject2? {
        val denyText = Pattern.compile("(?i)don.t allow|не дозволяти")
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val byId = device.findObjects(
                By.res("com.android.permissioncontroller:id/permission_deny_button")
            ).firstOrNull { it.visibleBounds.width() > 0 }
            if (byId != null) return byId
            val byText = device.findObjects(By.text(denyText))
                .firstOrNull { it.visibleBounds.width() > 0 }
            if (byText != null) return byText
            Thread.sleep(300)
        }
        return null
    }

    private fun clickText(text: String) {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) {
            dismissAnr()
            val node = device.findObjects(By.text(text)).firstOrNull { it.isEnabled }
            if (node != null) {
                node.click()
                return
            }
            Thread.sleep(500)
        }
        throw AssertionError("Text '$text' not found to click")
    }

    private fun scrollToText(text: String) {
        repeat(10) {
            dismissAnr()
            val node = device.findObjects(By.text(text)).firstOrNull {
                it.visibleBounds.width() > 0 &&
                    it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight
            }
            if (node != null) return
            val scrollable = device.findObject(By.scrollable(true))
            if (scrollable != null) {
                scrollable.scroll(Direction.DOWN, 0.6f)
            } else {
                val w = device.displayWidth
                val h = device.displayHeight
                device.swipe(w / 2, (h * 0.72).toInt(), w / 2, (h * 0.32).toInt(), 25)
            }
            Thread.sleep(700)
        }
        throw AssertionError("Text '$text' not visible after scrolling")
    }

    private fun dismissAnr() {
        repeat(3) {
            val title = device.findObjects(By.textContains("isn't responding")).firstOrNull() ?: return
            val buttonText = if (title.text.orEmpty().contains("Launcher")) "Close app" else "Wait"
            val button = device.findObject(By.text(buttonText)) ?: device.findObject(By.text("Wait"))
            runCatching { button?.click() }
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end &&
                device.findObjects(By.textContains("isn't responding")).isNotEmpty()
            ) {
                Thread.sleep(250)
            }
        }
    }

    private fun shellOut(command: String): ByteArray {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val out = ByteArrayOutputStream()
            input.copyTo(out)
            return out.toByteArray()
        }
    }

    private fun capture(name: String) {
        val pfd = instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private companion object {
        const val PKG = "ua.freenav.app"
        const val CHANNEL_ID = "alerts"
        const val NOTIFICATION_ID = 4203
    }
}
