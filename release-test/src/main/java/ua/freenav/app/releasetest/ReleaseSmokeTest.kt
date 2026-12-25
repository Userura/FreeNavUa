package ua.freenav.app.releasetest

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * End-to-end smoke test for the published release APK, driven like a real user:
 * starts the app, checks the data server, downloads the search data and the map
 * from GitHub (with SHA-256 checks), then searches an address offline.
 */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {

    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun launchCheckUpdatesDownloadMapAndSearch() {
        try {
            runFlow()
        } catch (e: Throwable) {
            // The activity is still open here, so the screenshot shows the real state.
            capture("screen-fail.png")
            throw e
        }
    }

    private fun runFlow() {
        val intent = Intent(Intent.ACTION_MAIN)
            .setClassName("ua.freenav.app", "ua.freenav.app.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        instrumentation.targetContext.startActivity(intent)

        // 1. Main screen. A clean install has no map yet.
        waitText("Карту України не завантажено", 60_000)
        capture("screen-start.png")
        // Turn "follow" off: the emulator GPS position is not in Ukraine,
        // and the map must stay over Ukraine to show its tiles.
        clickText("Слідувати: увімк.")
        waitText("Слідувати", 10_000)

        // 2. Open the maps dialog and load the manifest from GitHub.
        clickText("Завантажити карти")
        waitText("Карти та оновлення", 20_000)
        clickText("Перевірити оновлення")
        waitText("Карта України", 120_000)

        // 3. Download the address search data (12 MB) and wait for the hash check.
        scrollToText("Пошук адрес", down = true)
        val placesDownload = findButtonBelow("Пошук адрес", "Завантажити")
        assertTrue("places download button not found", placesDownload != null)
        placesDownload!!.click()
        waitTextBelow("Пошук адрес", "Завантажено · перевірено", 300_000)
        capture("screen-places.png")

        // 4. Download the map (163 MB) and wait for the hash check.
        scrollToText("Карта України", down = false)
        val mapDownload = findButtonBelow("Карта України", "Завантажити")
        assertTrue("map download button not found", mapDownload != null)
        mapDownload!!.click()
        waitTextBelow("Карта України", "Завантажено · перевірено", 600_000)
        capture("screen-dialog.png")

        // 5. Close the dialog: the "map not loaded" card must disappear.
        scrollToText("Закрити", down = true)
        clickText("Закрити")
        waitFor(30_000, "map card hidden") { !hasText("Карту України не завантажено") }
        waitText("Карти: завантажено · керувати", 30_000)
        // MapLibre loads the style and draws tiles in the background (slow without a GPU).
        capture("screen-map-before.png")
        try {
            waitFor(180_000, "map tiles on screen") { mapHasTiles() }
        } catch (e: Throwable) {
            capture("screen-map-missing.png")
            throw e
        }
        capture("screen-map.png")

        // 6. Offline address search from the downloaded file.
        val search = device.findObject(By.clazz("android.widget.EditText"))
        assertTrue("search field not found", search != null)
        search!!.click()
        Thread.sleep(1_000)
        runCatching { search.setText("Київ") }
        Thread.sleep(700)
        val typed = device.findObjects(By.clazz("android.widget.EditText"))
            .any { it.text?.contains("Київ") == true }
        if (!typed) {
            instrumentation.sendStringSync("Київ")
            Thread.sleep(1_000)
        }
        clickText("Знайти")
        waitFor(120_000, "search results") {
            device.findObjects(By.textContains("Київ")).any { it.className != "android.widget.EditText" }
        }
        Thread.sleep(2_000)
        capture("screen-search.png")
    }

    // ---- Helpers ----

    private fun hasText(text: String): Boolean = device.findObjects(By.text(text)).isNotEmpty()

    private fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(500)
        }
        throw AssertionError("Timeout waiting for: $what")
    }

    private fun waitText(text: String, timeoutMs: Long) {
        waitFor(timeoutMs, "text '$text'") { hasText(text) }
    }

    private fun waitTextBelow(title: String, text: String, timeoutMs: Long) {
        waitFor(timeoutMs, "'$text' below '$title'") {
            device.findObjects(By.text(text)).any { node ->
                val t = device.findObjects(By.text(title)).firstOrNull()
                t != null && node.visibleBounds.top >= t.visibleBounds.top
            }
        }
    }

    private fun clickText(text: String) {
        val end = System.currentTimeMillis() + 30_000
        var attempts = 0
        while (System.currentTimeMillis() < end) {
            val node = device.findObjects(By.text(text)).firstOrNull { it.isEnabled }
            if (node != null && attempts > 0) {
                node.click()
                return
            }
            if (node != null) {
                // A quick click works as soon as the node is on screen.
                node.click()
                return
            }
            attempts++
            Thread.sleep(500)
        }
        throw AssertionError("Text '$text' not found to click")
    }

    private fun findButtonBelow(title: String, buttonText: String): UiObject2? {
        for (attempt in 0..6) {
            val titleNode = device.findObjects(By.text(title)).firstOrNull()
            val titleVisible = titleNode != null &&
                titleNode.visibleBounds.width() > 0 && titleNode.visibleBounds.bottom in 0..device.displayHeight
            if (!titleVisible && attempt > 0) {
                // Title may be scrolled off the top: look above.
                scrollDialog(down = false)
            } else {
                scrollDialog(down = true)
            }
            Thread.sleep(700)
            val freshTitle = device.findObjects(By.text(title))
                .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.bottom in 0..device.displayHeight }
            if (freshTitle != null) {
                val button = device.findObjects(By.text(buttonText)).firstOrNull {
                    it.visibleBounds.top >= freshTitle.visibleBounds.top &&
                        it.visibleBounds.bottom <= device.displayHeight &&
                        it.isEnabled
                }
                if (button != null) return button
            }
        }
        return null
    }

    private fun scrollToText(text: String, down: Boolean) {
        repeat(8) {
            val node = device.findObjects(By.text(text))
                .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
            if (node != null) return
            scrollDialog(down)
            Thread.sleep(700)
        }
        throw AssertionError("Text '$text' not visible after scrolling")
    }

    private fun scrollDialog(down: Boolean) {
        val direction = if (down) Direction.DOWN else Direction.UP
        val scrollable = device.findObject(By.scrollable(true))
        if (scrollable != null) {
            scrollable.scroll(direction, 0.6f)
        } else {
            val w = device.displayWidth
            val h = device.displayHeight
            if (down) device.swipe(w / 2, (h * 0.72).toInt(), w / 2, (h * 0.32).toInt(), 25)
            else device.swipe(w / 2, (h * 0.32).toInt(), w / 2, (h * 0.72).toInt(), 25)
        }
    }

    /** True when the visible map area is not just the plain style background. */
    private fun mapHasTiles(): Boolean {
        val png = runCatching { shellOut("screencap -p") }.getOrNull() ?: return false
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return false
        val top = bitmap.height * 20 / 100
        val bottom = bitmap.height * 45 / 100
        val colors = HashSet<Int>()
        var nonBackground = 0
        var total = 0
        var y = top
        while (y < bottom) {
            var x = bitmap.width * 5 / 100
            while (x < bitmap.width * 95 / 100) {
                val color = bitmap.getPixel(x, y) and 0xFFFFFF
                colors.add(color and 0xF8F8F8.toInt())
                if (color != 0xCCCCCC) nonBackground++
                total++
                x += 8
            }
            y += 8
        }
        return colors.size >= 5 && nonBackground > total / 20
    }

    private fun shellOut(command: String): ByteArray {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val out = ByteArrayOutputStream()
            input.copyTo(out)
            return out.toByteArray()
        }
    }

    /** Saves a screenshot on the emulator so the workflow can pull it and show it. */
    private fun capture(name: String) {
        val pfd = instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }
}
