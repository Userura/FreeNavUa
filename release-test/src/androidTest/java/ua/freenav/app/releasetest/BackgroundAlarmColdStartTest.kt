package ua.freenav.app.releasetest

import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Cold-start check of the background alert alarm.
 *
 * The test runs in its own driver app (ua.freenav.app.releasetest), so the app
 * under test (ua.freenav.app, debug build) can be closed and its process killed.
 * The alarm set in AlarmManager must start a new app process by itself and the
 * new process must post the alert notification.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundAlarmColdStartTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    /** Kyiv is a whole oblast in the district index, so the report is short and stable. */
    private val airAlertReport = """
        ## 3. CURRENT WARNING STATUS

        **Kyiv (Київ)** — air raid alert in effect since 12:35. Alert level: yellow (drone level).
    """.trimIndent()

    @Test
    fun alarmStartsKilledAppAndPostsNotification() {
        shellOut("cmd statusbar collapse")
        grantPermissions()
        addTestLocationProviders()
        pushTestLocation()
        try {
            // The run script writes the test prefs before the test starts: a fixed
            // alert report and a 60 s delay, so the app can be killed before the alarm.
            val prepared = prefXml()
            Log.i(TAG, "prepared prefs='$prepared'")
            assertTrue(
                "test prefs were not prepared: '$prepared'",
                prepared.contains("background_alerts_test_delay_ms") &&
                    prepared.contains("background_alerts_test_report")
            )
            // On the Android 11 emulator MapLibre's Vulkan map may crash the app at
            // start (emulator goldfish memory map error). Try the settings screen
            // first; if the app does not start, turn alerts on through a debug-only
            // broadcast instead.
            var useReceiverPath = false
            val uiEnabled = try {
                openAppAndEnableViaUi()
                true
            } catch (e: AssertionError) {
                if (Build.VERSION.SDK_INT != Build.VERSION_CODES.R) throw e
                Log.i(TAG, "UI path failed, using the test broadcast: ${e.message}")
                false
            }
            if (!uiEnabled) {
                useReceiverPath = true
                shellOut("am broadcast -f 0x20 -a $TEST_ENABLE_ACTION -n $PKG/.alerts.BootReceiver")
                waitFor(20_000, "alerts turned on by test broadcast") {
                    prefXml().contains("background_alerts_enabled\" value=\"true\"")
                }
            }
            val alarms = String(shellOut("dumpsys alarm"))
            assertTrue(
                "AlarmManager has no alert alarm",
                alarms.contains("ua.freenav.app.action.CHECK_ALERTS")
            )
            val oldPid = String(shellOut("pidof $PKG")).trim()
            if (!useReceiverPath) assertTrue("app process not found", oldPid.isNotEmpty())

            // Close the app and kill its process. The alarm must stay in AlarmManager.
            device.pressHome()
            waitFor(15_000, "app closed") { !isAppResumed() }
            val killEnd = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < killEnd &&
                String(shellOut("pidof $PKG")).trim().isNotEmpty()
            ) {
                shellOut("am kill $PKG")
                Thread.sleep(800)
            }
            val afterKill = String(shellOut("pidof $PKG")).trim()
            Log.i(TAG, "old pid=$oldPid, pid after kill='$afterKill'")
            assertTrue("app process was not killed: $afterKill", afterKill.isEmpty())
            assertFalse("app must stay closed before the alarm", isAppResumed())

            // The alarm itself must start a new process, which posts the notification.
            val startedAt = System.currentTimeMillis()
            var newPid = ""
            var notified = false
            // Inexact alarms can be delivered up to ~30 s late on Android 11+.
            val end = System.currentTimeMillis() + 240_000
            while (System.currentTimeMillis() < end) {
                pushTestLocation()
                val pid = String(shellOut("pidof $PKG")).trim()
                if (pid.isNotEmpty() && pid != oldPid) newPid = pid
                if (newPid.isNotEmpty() &&
                    String(shellOut("dumpsys notification --noredact")).contains("Повітряна тривога")
                ) {
                    notified = true
                    break
                }
                Thread.sleep(700)
            }
            Log.i(
                TAG,
                "alarm started pid=$newPid notified=$notified after " +
                    "${System.currentTimeMillis() - startedAt} ms"
            )
            assertTrue("alarm did not start a new app process", newPid.isNotEmpty() && newPid != oldPid)
            assertTrue("alarm did not post the alert notification", notified)
            assertFalse("app must stay closed after the alarm", isAppResumed())
            waitFor(10_000, "alert key saved by the alarm check") {
                prefXml().contains("Київ|Київ|AIR")
            }
            // The check sets the next alarm 15 minutes ahead.
            assertTrue(
                "next alarm was not scheduled",
                String(shellOut("dumpsys alarm")).contains("ua.freenav.app.action.CHECK_ALERTS")
            )
            // The notification is visible in the shade while the app stays closed.
            shellOut("cmd statusbar expand-notifications")
            waitText("Повітряна тривога", 15_000)
            waitFor(10_000, "notification text") { hasText("Ваш район: Київ, Київ.") }
            Thread.sleep(1_500)
            capture("screen-alert-cold-notification.png")
        } finally {
            shellOut("cmd statusbar collapse")
            runCatching { shellOut("am force-stop $PKG") }
            runCatching { device.pressHome() }
            removeTestLocationProviders()
            runCatching { shellOut("pm clear $PKG") }
        }
    }

    // ---- App state prepared from outside the app process ----

    private fun prefXml(): String =
        String(shellOut("run-as $PKG cat /data/user/0/$PKG/shared_prefs/freenav.xml"))

    /** True when the app's activity is in the foreground. */
    private fun isAppResumed(): Boolean =
        String(shellOut("dumpsys activity activities"))
            .lines()
            .any { it.contains("ResumedActivity") && it.contains(PKG) }

    // ---- Permissions, location and UI helpers ----

    private fun grantPermissions() {
        shellOut("pm grant $PKG android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant $PKG android.permission.ACCESS_COARSE_LOCATION")
        shellOut("pm grant $PKG android.permission.ACCESS_BACKGROUND_LOCATION")
        shellOut("pm grant $PKG android.permission.POST_NOTIFICATIONS")
    }

    private fun addTestLocationProviders() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            // Android 10 has no "cmd location providers" command and blocks mock
            // location for the driver app. The run script feeds the emulator GPS
            // instead; keep only the GPS provider, so the check does not wait on
            // the network provider.
            shellOut("settings put secure location_providers_allowed gps")
            return
        }
        shellOut("appops set com.android.shell android:mock_location allow")
        for (provider in TEST_PROVIDERS) {
            shellOut("cmd location providers add-test-provider $provider")
            shellOut("cmd location providers set-test-provider-enabled $provider true")
        }
    }

    private fun pushTestLocation() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) return
        for (provider in TEST_PROVIDERS) {
            shellOut(
                "cmd location providers set-test-provider-location $provider " +
                    "--location 50.4501,30.5234 --accuracy 5"
            )
        }
    }

    private fun removeTestLocationProviders() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            runCatching {
                shellOut("settings put secure location_providers_allowed gps,network")
            }
            return
        }
        for (provider in TEST_PROVIDERS) {
            runCatching { shellOut("cmd location providers set-test-provider-enabled $provider false") }
            runCatching { shellOut("cmd location providers remove-test-provider $provider") }
        }
        runCatching { shellOut("appops set com.android.shell android:mock_location default") }
    }

    /** Opens the app and turns the "Тривоги у фоні" switch on in the settings dialog. */
    private fun openAppAndEnableViaUi() {
        val uiTimeout = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) 45_000L else 120_000L
        openApp(uiTimeout)
        openAppSettingsDialog()
        pushTestLocation()
        clickBackgroundAlertsSwitch()
        waitFor(20_000, "alerts switch turned on") {
            prefXml().contains("background_alerts_enabled\" value=\"true\"")
        }
    }

    private fun openApp(timeoutMs: Long = 120_000) {
        dismissAnr()
        shellOut("am start -W -n $PKG/.MainActivity")
        waitFor(timeoutMs, "settings button on main screen") {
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

    private fun switches(): List<UiObject2> {
        val list = ArrayList<UiObject2>()
        list += device.findObjects(By.checkable(true))
        list += device.findObjects(By.clazz("android.widget.Switch"))
        return list.filter { it.visibleBounds.width() > 0 }.sortedBy { it.visibleBounds.top }
    }

    /** Taps the "Тривоги у фоні" switch in the same row as its label. */
    private fun clickBackgroundAlertsSwitch() {
        scrollToText("Тривоги у фоні")
        val label = device.findObjects(By.text("Тривоги у фоні"))
            .filter { it.visibleBounds.width() > 0 }
            .minByOrNull { it.visibleBounds.top }
        assertTrue("background alerts row not found", label != null)
        val y = label!!.visibleBounds.centerY()
        val sw = switches()
            .filter { it.visibleBounds.top >= label.visibleBounds.top - 50 }
            .minByOrNull { abs(it.visibleBounds.centerY() - y) }
        assertTrue("background alerts switch not found", sw != null)
        sw!!.click()
    }

    private fun hasText(text: String): Boolean = device.findObjects(By.text(text)).isNotEmpty()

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
        const val TAG = "FreeNavAlarm"
        const val PKG = "ua.freenav.app"
        const val TEST_ENABLE_ACTION = "ua.freenav.app.action.TEST_ENABLE_ALERTS"
        val TEST_PROVIDERS = listOf("gps", "network")
    }
}
