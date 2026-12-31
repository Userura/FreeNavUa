package ua.freenav.app.releasetest

import android.os.ParcelFileDescriptor
import android.util.Base64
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
        // Long enough to close the app and kill its process before the alarm fires.
        val delayMs = 30_000L
        shellOut("cmd statusbar collapse")
        shellOut("pm clear $PKG")
        grantPermissions()
        addTestLocationProviders()
        pushTestLocation()
        try {
            writeTestPrefs(delayMs)
            // Open the app and turn the switch on: this sets the alarm in AlarmManager.
            openApp()
            openAppSettingsDialog()
            pushTestLocation()
            clickBackgroundAlertsSwitch()
            waitFor(20_000, "alerts switch turned on") {
                prefXml().contains("background_alerts_enabled\" value=\"true\"")
            }
            val alarms = String(shellOut("dumpsys alarm"))
            assertTrue(
                "AlarmManager has no alert alarm",
                alarms.contains("ua.freenav.app.action.CHECK_ALERTS")
            )
            val oldPid = String(shellOut("pidof $PKG")).trim()
            assertTrue("app process not found", oldPid.isNotEmpty())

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
            val end = System.currentTimeMillis() + 60_000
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

    /**
     * Writes the app test prefs while the app is not running: the fixed alert report
     * and a longer delay before the first check. The debug build reads them.
     */
    private fun writeTestPrefs(delayMs: Long) {
        val xml = buildString {
            append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n")
            append("<map>\n")
            append("    <boolean name=\"background_alerts_enabled\" value=\"false\" />\n")
            append("    <long name=\"background_alerts_test_delay_ms\" value=\"$delayMs\" />\n")
            append("    <string name=\"background_alerts_test_report\">${xmlEscape(airAlertReport)}</string>\n")
            append("</map>\n")
        }
        val b64 = Base64.encodeToString(xml.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val dir = "/data/user/0/$PKG/shared_prefs"
        val file = "$dir/freenav.xml"
        val out = String(
            shellOut("run-as $PKG sh -c 'mkdir -p $dir && echo $b64 | base64 -d > $file' 2>&1")
        )
        val written = prefXml()
        Log.i(TAG, "write prefs out='$out' file='$written'")
        assertTrue("test prefs were not written: out='$out' file='$written'", written.contains("background_alerts_test_delay_ms"))
        assertTrue("test report was not written", written.contains("background_alerts_test_report"))
    }

    private fun prefXml(): String =
        String(shellOut("run-as $PKG cat shared_prefs/freenav.xml 2>/dev/null"))

    private fun xmlEscape(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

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
    }
}
