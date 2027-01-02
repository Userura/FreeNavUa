package ua.freenav.app.smoke

import android.app.Application
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.ByteArrayOutputStream
import java.util.regex.Pattern

/**
 * End-to-end smoke test shared by both emulator runs (debug build and published
 * release APK), driven like a real user: starts the app, checks the data server,
 * downloads the search data and the map from GitHub (with SHA-256 checks), then
 * searches an address offline.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
abstract class SmokeTestBase {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    /**
     * About screen: open Settings, tap "Про застосунок" and check that the
     * dialog shows the app name, the installed version, the package name and
     * the repository link.
     */
    @Test
    fun test0AboutScreen() {
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_COARSE_LOCATION")
        stopApp()
        shellOut("am start -W -n $APP_PACKAGE/.MainActivity")
        try {
            waitFor(90_000, "settings button on the main screen") {
                device.findObjects(By.desc("Налаштування")).isNotEmpty()
            }
            val settings = device.findObject(By.desc("Налаштування"))
            assertTrue("settings button not found", settings != null)
            settings!!.click()
            waitText("Налаштування", 20_000)
            scrollToText("Про застосунок", down = true)
            clickText("Відкрити")
            waitFor(20_000, "About screen fields") {
                hasText("FreeNavUa") && hasText("$APP_PACKAGE") &&
                    hasText("https://github.com/Userura/FreeNavUa")
            }
            val dump = shellOut("dumpsys package $APP_PACKAGE").decodeToString()
            val versionName = Regex("versionName=(\\S+)").find(dump)?.groupValues?.get(1)
            val versionCode = Regex("versionCode=(\\d+)").find(dump)?.groupValues?.get(1)
            assertTrue("versionName not found in package dump", !versionName.isNullOrBlank())
            assertTrue("versionCode not found in package dump", !versionCode.isNullOrBlank())
            waitText("$versionName ($versionCode)", 10_000)
            Thread.sleep(1_500)
            capture("screen-about.png")
            // Copy the version and package to the clipboard.
            clickText("Копіювати версію й пакет")
            waitText("Скопійовано", 10_000)
            capture("screen-about-copy.png")
            // The repository link must open a browser with the repository address.
            shellOut("logcat -c")
            val link = device.findObject(By.text("https://github.com/Userura/FreeNavUa"))
            assertTrue("repository link not found", link != null)
            link!!.click()
            waitFor(20_000, "repository link intent") {
                val log = shellOut("logcat -d -t 300").decodeToString()
                log.contains("FreeNavAbout") && log.contains("open https://github.com/Userura/FreeNavUa")
            }
            Thread.sleep(2_500)
            capture("screen-about-link.png")
            shellOut("input keyevent 4")
            waitText("Про застосунок", 20_000)
            clickText("Закрити")
            // The update check must see the published release as the current version.
            waitFor(20_000, "settings closed after About") {
                device.findObjects(By.desc("Налаштування")).isNotEmpty()
            }
            val settings2 = device.findObject(By.desc("Налаштування"))
            assertTrue("settings button not found", settings2 != null)
            settings2!!.click()
            waitText("Налаштування", 20_000)
            scrollToText("Перевірити оновлення", down = true)
            clickText("Перевірити оновлення")
            waitFor(60_000, "update check result") { hasText("У вас остання версія") }
            capture("screen-about-update.png")
            scrollToText("Закрити", down = true)
            clickText("Закрити")
        } catch (e: Throwable) {
            capture("screen-about-fail.png")
            throw e
        }
    }

    /**
     * App update from the published data release: start from an older installed
     * APK, check for updates, download the new APK with its hash check and
     * confirm through the system installer.
     */
    @Test
    fun test0AppUpdate() {
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_COARSE_LOCATION")
        stopApp()
        shellOut("am start -W -n $APP_PACKAGE/.MainActivity")
        val initialDump = shellOut("dumpsys package $APP_PACKAGE").decodeToString()
        val oldCode = Regex("versionCode=(\\d+)").find(initialDump)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        try {
            waitFor(90_000, "main screen for update test") {
                device.findObjects(By.desc("Налаштування")).isNotEmpty()
            }
            val settings = device.findObject(By.desc("Налаштування"))
            assertTrue("settings button not found", settings != null)
            settings!!.click()
            waitText("Налаштування", 20_000)
            scrollToText("Перевірити оновлення", down = true)
            clickText("Перевірити оновлення")
            waitFor(60_000, "update offer") {
                hasTextContains("Доступна версія") || hasText("У вас остання версія")
            }
            assertTrue(
                "new version was not offered",
                hasTextContains("Доступна версія")
            )
            Thread.sleep(1_500)
            capture("screen-update-offer.png")
            clickText("Завантажити оновлення")
            waitFor(300_000, "update APK downloaded and verified") {
                hasTextContains("готова до встановлення") || hasTextContains("Помилка:")
            }
            assertTrue("update download failed", !hasTextContains("Помилка:"))
            Thread.sleep(1_500)
            capture("screen-update-ready.png")
            shellOut("appops set $APP_PACKAGE REQUEST_INSTALL_PACKAGES allow")
            clickText("Встановити оновлення")
            // The system installer can show one or two positive buttons.
            val end = System.currentTimeMillis() + 180_000
            var installed = false
            while (System.currentTimeMillis() < end) {
                val dump = shellOut("dumpsys package $APP_PACKAGE").decodeToString()
                val code = Regex("versionCode=(\\d+)").find(dump)?.groupValues?.get(1)
                if ((code?.toIntOrNull() ?: 0) > oldCode) {
                    installed = true
                    break
                }
                for (label in listOf("Update", "Install", "Install anyway", "Оновити", "Встановити", "Встановити все одно", "Усе одно встановити", "OK")) {
                    val button = device.findObjects(By.text(label)).firstOrNull { it.isEnabled }
                    if (button != null) {
                        runCatching { button.click() }
                        Thread.sleep(1_000)
                        break
                    }
                }
                Thread.sleep(1_500)
            }
            assertTrue("updated version was not installed over $oldCode", installed)
            Thread.sleep(2_000)
            capture("screen-update-installed.png")
        } catch (e: Throwable) {
            capture("screen-update-fail.png")
            throw e
        }
    }

    /**
     * Route and headlight reminder: download the search data and the road graph
     * of one region (Kyiv oblast), find a destination inside it, tap the explicit
     * "Побудувати маршрут" button, start navigation and check the "Увімкніть фари"
     * reminder and its setting.
     */
    @Test
    fun test0RouteHeadlightReminder() {
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant $APP_PACKAGE android.permission.ACCESS_COARSE_LOCATION")
        stopApp()
        shellOut("am start -W -n $APP_PACKAGE/.MainActivity")
        try {
            waitFor(90_000, "main screen for route test") {
                hasText("Карту України не завантажено") || hasText("Карти: завантажено · керувати") ||
                    hasText("Карти: не завантажено · завантажити")
            }
            if (hasText("Завантажити карти")) {
                clickText("Завантажити карти")
            } else {
                clickText("Карти: завантажено · керувати")
            }
            waitText("Карти та оновлення", 20_000)
            clickText("Перевірити оновлення")
            waitText("Карта України", 120_000)
            // Download two neighboring regions: the emulator GPS is in Kyiv
            // (Kyiv oblast) and the destination Zhytomyr is in Zhytomyr oblast.
            // The route must cross the border between the two regional graphs.
            selectRegions("Київська область", "Житомирська область")

            scrollToText("Завантажити всі файли", down = true)
            clickText("Завантажити всі файли")
            waitText("Усі файли завантажено", 700_000)
            scrollToText("Закрити", down = true)
            clickText("Закрити")
            waitFor(20_000, "maps dialog closed") {
                device.findObjects(By.text("Карти та оновлення")).isEmpty()
            }

            waitFor(120_000, "GPS position on the dashboard") {
                hasTextContains("Точність:") || hasTextContains("Позиція: за датчиками")
            }

            enterSearchText("Житомир")
            clickText("Знайти")
            waitFor(240_000, "Zhytomyr search result with route button") {
                device.findObjects(By.text("Побудувати маршрут")).any { it.isEnabled }
            }
            Thread.sleep(1_000)
            capture("screen-route-button.png")
            clickText("Побудувати маршрут")
            waitText("Почати навігацію", 300_000)
            waitFor(240_000, "route panel alert info") {
                hasTextContains("Тривоги:") || hasText("Тривог на маршруті немає") ||
                    hasTextContains("Тривог в Україні") || hasTextContains("Тривоги недоступні")
            }
            Thread.sleep(1_500)
            capture("screen-route-built.png")

            clickText("Почати навігацію")
            waitText("Навігація: Житомир", 60_000)
            waitText("Увімкніть фари", 60_000)
            Thread.sleep(1_500)
            capture("screen-headlight-reminder.png")

            clickText("Завершити")
            waitText("Скасувати", 60_000)
            clickText("Скасувати")
            waitFor(60_000, "dashboard after route test") {
                hasText("Слідувати: увімкн.") || hasText("Слідувати") || hasText("В центр")
            }

            // The reminder turned on when the route was built and is saved.
            val settings = device.findObject(By.desc("Налаштування"))
            assertTrue("settings button not found", settings != null)
            settings!!.click()
            waitText("Налаштування", 20_000)
            scrollToText("Нагадування про фари", down = true)
            waitFor(20_000, "headlight reminder setting is on") {
                hasTextContains("Увімкнено: нагадує про фари під час навігації")
            }
            Thread.sleep(1_500)
            capture("screen-headlight-setting.png")
            scrollToText("Закрити", down = true)
            clickText("Закрити")
        } catch (e: Throwable) {
            capture("screen-route-headlight-fail.png")
            throw e
        }
    }

    @Test
    fun test1LaunchCheckUpdatesDownloadMapAndSearch() {
        // Start the app under test with a shell command: the driver app does not
        // share a process with it, so UiAutomator talks to it like a real user.
        // In the debug run the test lives in the app itself, so this starts the
        // activity in the already instrumented process.
        stopApp()
        shellOut("pm grant ua.freenav.app android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant ua.freenav.app android.permission.ACCESS_COARSE_LOCATION")
        // Silent test providers replace GPS and network: both stay on but send
        // no fix, so the first screen shows the "no GPS fix" status.
        enableSilentLocationProviders()
        shellOut("am start -W -n ua.freenav.app/.MainActivity")
        try {
            runFlow()
        } catch (e: Throwable) {
            // The activity is still open here, so the screenshot shows the real state.
            capture("screen-fail.png")
            throw e
        } finally {
            restoreRealLocationProviders()
        }
    }

    /**
     * Dark theme run: works on its own. It switches the app to the dark theme,
     * downloads the maps and the road graph of two regions if they are missing,
     * then searches the destination, builds the route, starts navigation and
     * captures every dark theme screen. Screenshots are screen-dark-*.
     */
    @Test
    fun test2DarkThemeNavigation() {
        shellOut("pm grant ua.freenav.app android.permission.ACCESS_FINE_LOCATION")
        shellOut("pm grant ua.freenav.app android.permission.ACCESS_COARSE_LOCATION")
        stopApp()
        shellOut("am start -W -n ua.freenav.app/.MainActivity")
        try {
            runDarkFlow()
        } catch (e: Throwable) {
            capture("screen-dark-fail.png")
            throw e
        }
    }

    /**
     * Launch check with the system location switch off: the app must notice it
     * at startup, show the "location off" dialog and offer the enable button.
     */
    @Test
    fun test3LocationOffPromptOnLaunch() {
        shellOut("cmd location set-location-enabled false")
        try {
            shellOut("pm grant ua.freenav.app android.permission.ACCESS_FINE_LOCATION")
            shellOut("pm grant ua.freenav.app android.permission.ACCESS_COARSE_LOCATION")
            stopApp()
            shellOut("am start -W -n ua.freenav.app/.MainActivity")
            waitFor(90_000, "location off dialog") {
                hasText("Геолокація вимкнена")
            }
            waitText("Пізніше", 20_000)
            Thread.sleep(1_500)
            capture("screen-location-off-dialog.png")
            clickText("Пізніше")
            waitText("Увімкнути геолокацію", 30_000)
            Thread.sleep(1_500)
            capture("screen-location-off.png")
        } finally {
            // Restore the switch for the other tests in this run.
            shellOut("cmd location set-location-enabled true")
            stopApp()
        }
    }

    private fun runDarkFlow() {
        waitFor(90_000, "main screen in dark run") {
            hasText("Карти: завантажено · керувати") ||
                hasText("Карти: не завантажено · завантажити") ||
                hasText("Карту України не завантажено")
        }
        val mapsLoaded = hasText("Карти: завантажено · керувати")
        // Switch the app to the dark theme first, so every screen below is dark.
        val settings = device.findObject(By.desc("Налаштування"))
        assertTrue("settings button not found", settings != null)
        settings!!.click()
        waitText("Темна", 20_000)
        clickText("Темна")
        Thread.sleep(2_000)
        capture("screen-dark-settings.png")
        // Landscape in dark theme: the settings dialog stays open and fits.
        inLandscape("dark settings") {
            waitText("Налаштування", 20_000)
            capture("screen-dark-landscape-settings.png")
        }
        scrollToText("Закрити", down = true)
        clickText("Закрити")
        waitFor(20_000, "settings closed") { device.findObjects(By.desc("Налаштування")).isNotEmpty() }
        Thread.sleep(2_000)
        capture("screen-dark-start.png")

        // Dark maps dialog: show it always, and download the maps of the Kyiv
        // and Zhytomyr regions when they are not loaded yet, so this test can
        // run alone on a clean install.
        if (hasText("Завантажити карти")) {
            clickText("Завантажити карти")
        } else if (hasText("Карти: завантажено · керувати")) {
            clickText("Карти: завантажено · керувати")
        } else {
            clickText("Карти: не завантажено · завантажити")
        }
        waitText("Карти та оновлення", 20_000)
        Thread.sleep(1_500)
        capture("screen-dark-maps-dialog.png")
        if (!mapsLoaded) {
            clickText("Перевірити оновлення")
            waitText("Карта України", 120_000)
            // Kyiv city is a separate region: it has the street tiles for the
            // close-up map over the emulator GPS position.
            selectRegions("місто Київ", "Київська область", "Житомирська область")
            Thread.sleep(1_500)
            capture("screen-dark-regions.png")
            // The button stays right under the region picker on this dialog.
            clickText("Завантажити всі файли")
            waitText("Усі файли завантажено", 700_000)
            Thread.sleep(1_500)
            capture("screen-dark-maps-loaded.png")
        }
        scrollToText("Закрити", down = true)
        clickText("Закрити")
        waitFor(20_000, "maps dialog closed") {
            device.findObjects(By.text("Карти та оновлення")).isEmpty()
        }

        // Landscape in dark theme: the main screen (dashboard) with the map.
        inLandscape("dark dashboard") {
            waitFor(20_000, "dark dashboard in landscape") {
                (hasText("Слідувати") || hasText("Слідувати: увімк.")) && hasText("В центр")
            }
            runCatching { waitFor(60_000, "map tiles in dark landscape") { mapHasTiles() } }
            Thread.sleep(1_500)
            capture("screen-dark-landscape-dashboard.png")
        }

        waitFor(120_000, "GPS position on the dashboard (dark)") {
            hasTextContains("Точність:") || hasTextContains("Позиція: за датчиками")
        }
        // Close-up map with streets and labels: center on the GPS point (Kyiv)
        // and give the slow emulator time to draw the vector tiles and labels.
        runCatching { clickText("В центр") }
        Thread.sleep(12_000)
        capture("screen-dark-streets.png")
        inLandscape("dark streets") {
            waitFor(20_000, "dark streets in landscape") {
                (hasText("Слідувати") || hasText("Слідувати: увімк.")) && hasText("В центр")
            }
            Thread.sleep(8_000)
            capture("screen-dark-landscape-streets.png")
        }

        // Offline search for the destination (Zhytomyr region).
        enterSearchText("Житомир")
        clickText("Знайти")
        waitFor(240_000, "Zhytomyr search result with route button") {
            device.findObjects(By.text("Побудувати маршрут")).any { it.isEnabled }
        }
        Thread.sleep(1_500)
        capture("screen-dark-search.png")
        clickText("Побудувати маршрут")
        waitText("Почати навігацію", 300_000)
        waitFor(240_000, "route panel alert info in dark theme") {
            hasTextContains("Тривоги:") || hasText("Тривог на маршруті немає") ||
                hasTextContains("Тривог в Україні") || hasTextContains("Тривоги недоступні")
        }
        Thread.sleep(1_500)
        capture("screen-dark-route.png")

        // Start navigation: instruction panel, speed, headlight reminder and
        // alert banner in the dark theme.
        clickText("Почати навігацію")
        waitText("Навігація: Житомир", 60_000)
        waitFor(90_000, "route alert status in dark theme") {
            hasText("Ракетна небезпека") || hasText("Повітряна тривога") ||
                hasText("Тривог на маршруті немає") || hasTextContains("Тривоги недоступні")
        }
        runCatching { waitText("Увімкніть фари", 20_000) }
        Thread.sleep(2_000)
        capture("screen-dark-nav.png")
        // Landscape navigation in the dark theme.
        inLandscape("dark navigation") {
            waitFor(30_000, "dark landscape navigation") {
                hasText("Навігація: Житомир") && hasText("Завершити")
            }
            Thread.sleep(1_500)
            capture("screen-dark-landscape-nav.png")
        }

        // Finish the trip, cancel the route and open the extra controls (▼)
        // on the dashboard: position shift, trip log, OBD-II.
        clickText("Завершити")
        waitText("Скасувати", 60_000)
        Thread.sleep(1_500)
        capture("screen-dark-route-after.png")
        clickText("Скасувати")
        waitFor(60_000, "dashboard after trip") {
            hasText("Слідувати: увімк.") || hasText("Слідувати") || hasText("В центр")
        }
        Thread.sleep(1_500)
        capture("screen-dark-dashboard.png")
        val more = device.findObject(By.text("▼"))
        assertTrue("more button not found", more != null)
        more!!.click()
        Thread.sleep(2_000)
        capture("screen-dark-more.png")

        // Dark settings: the headlight reminder row.
        val settings2 = device.findObject(By.desc("Налаштування"))
        assertTrue("settings button not found after trip", settings2 != null)
        settings2!!.click()
        waitText("Налаштування", 20_000)
        scrollToText("Нагадування про фари", down = true)
        Thread.sleep(1_500)
        capture("screen-dark-headlight-setting.png")
        scrollToText("Закрити", down = true)
        clickText("Закрити")
        waitFor(20_000, "settings closed after trip") {
            device.findObjects(By.desc("Налаштування")).isNotEmpty()
        }

        // Landscape in dark theme: the route panel must fit the low screen.
        enterSearchText("Житомир")
        clickText("Знайти")
        waitFor(240_000, "Zhytomyr search result for dark landscape route") {
            device.findObjects(By.text("Побудувати маршрут")).any { it.isEnabled }
        }
        clickText("Побудувати маршрут")
        waitText("Почати навігацію", 300_000)
        waitFor(240_000, "route panel alert info in dark theme (landscape step)") {
            hasTextContains("Тривоги:") || hasText("Тривог на маршруті немає") ||
                hasTextContains("Тривог в Україні") || hasTextContains("Тривоги недоступні")
        }
        Thread.sleep(1_500)
        inLandscape("dark route") {
            waitText("Почати навігацію", 30_000)
            runCatching { waitFor(60_000, "map tiles in dark landscape (route)") { mapHasTiles() } }
            Thread.sleep(1_500)
            capture("screen-dark-landscape-route.png")
        }
    }

    private fun runFlow() {
        // 1. Main screen. A clean install has no map yet.
        waitText("Карту України не завантажено", 60_000)
        capture("screen-start.png")
        // 1a. GPS is on but gives no fix: the strip first says "searching",
        // then changes to a calm message after 20 seconds.
        waitFor(20_000, "searching location status at start") {
            hasText("Пошук супутників…") || hasText("Пошук GPS і мережі…")
        }
        val searchingSeenAt = System.currentTimeMillis()
        Thread.sleep(8_000)
        capture("screen-gps-searching.png")
        // No UI queries while waiting: on this emulator frames and accessibility
        // updates are very slow, and polling every 0.5 s delays the new status.
        Thread.sleep(32_000)
        // On a very slow emulator the new status can appear later than a minute.
        waitFor(180_000, "calm location status after 20 s without GPS fix") {
            hasText("Позицію не знайдено") &&
                (hasTextContains("сигналу немає") || hasText("Супутників не видно"))
        }
        android.util.Log.i("FreeNavSmoke", "calm location status after ${System.currentTimeMillis() - searchingSeenAt} ms")
        Thread.sleep(1_500)
        capture("screen-gps-timeout.png")
        // Real GPS and network are back; restart the app so it asks for them again.
        // Stop the app first: its GNSS status callback must be gone before the
        // test providers are removed, or the system location service can hang.
        stopApp()
        restoreRealLocationProviders()
        Thread.sleep(3_000)
        shellOut("am start -W -n ua.freenav.app/.MainActivity")
        waitText("Карту України не завантажено", 60_000)
        // Turn "follow" off: the emulator GPS position is not in Ukraine,
        // and the map must stay over Ukraine to show its tiles.
        clickText("Слідувати: увімк.")
        waitText("Слідувати", 10_000)

        // 1b. Settings menu: open it and switch the theme.
        val settings = device.findObject(By.desc("Налаштування"))
        assertTrue("settings button not found", settings != null)
        settings!!.click()
        waitText("Налаштування", 20_000)
        waitText("Світла", 10_000)
        clickText("Темна")
        Thread.sleep(1_500)
        capture("screen-settings-dark.png")
        clickText("Автоматична")
        waitText("Світла", 10_000)
        capture("screen-settings.png")
        // Landscape: the settings dialog stays open and fits the low screen.
        inLandscape("settings") {
            waitText("Налаштування", 20_000)
            capture("screen-landscape-settings.png")
        }

        // 1c. Check for an app update inside the settings menu.
        scrollToText("Перевірити оновлення", down = true)
        clickText("Перевірити оновлення")
        waitFor(60_000, "app update check result") {
            hasText("У вас остання версія") || hasText("Доступна версія") || hasText("Завантаження:")
        }
        Thread.sleep(1_000)
        capture("screen-settings-update.png")
        scrollToText("Закрити", down = true)
        clickText("Закрити")
        waitFor(20_000, "settings closed") { device.findObjects(By.desc("Налаштування")).isNotEmpty() }

        // 2. Open the maps dialog and load the manifest from GitHub.
        clickText("Завантажити карти")
        waitText("Карти та оновлення", 20_000)
        clickText("Перевірити оновлення")
        waitText("Карта України", 120_000)
        // The full flow uses all of Ukraine (Kyiv and Nikopol) as the region.
        selectRegion("Уся Україна")
        waitText("Карта України", 20_000)

        // 3. Download the address search data (12 MB) and wait for the hash check.
        downloadFromCard("Пошук адрес", down = true, timeoutMs = 300_000)
        capture("screen-places.png")

        // 4. Download the place-of-interest data (shops, pharmacies, fuel stations).
        downloadFromCard("Заклади", down = true, timeoutMs = 120_000)

        // 4a. Download the exact house address index (about 28 MB).
        downloadFromCard("Адреси будинків", down = true, timeoutMs = 180_000)

        // 4b. Download the road graph (305 MB) for offline routing.
        downloadFromCard("Дороги для маршрутів", down = false, timeoutMs = 600_000)

        // 5. Download the map (about 600 MB) and wait for the hash check.
        downloadFromCard("Карта України", down = false, timeoutMs = 900_000)
        capture("screen-dialog.png")

        // 6. Close the dialog: the "map not loaded" card must disappear.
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

        // 6b. Landscape: the main screen (dashboard) keeps the map visible.
        inLandscape("dashboard") {
            waitFor(20_000, "dashboard in landscape") { hasText("Слідувати") && hasText("В центр") }
            // The map view is rebuilt after the rotation: wait for its tiles.
            runCatching { waitFor(60_000, "map tiles in landscape") { mapHasTiles() } }
            Thread.sleep(1_500)
            capture("screen-landscape-dashboard.png")
        }

        // 6c. Zoom out to the whole country: only Ukraine is visible now
        // (a mask hides the neighbouring countries).
        // The map redraws on every pinch; give the slow emulator time to keep up,
        // or the system sees the app as unresponsive and shows an ANR dialog.
        repeat(5) {
            pinch(cx = device.displayWidth / 2, cy = device.displayHeight * 45 / 100, from = 380f, to = 60f)
            Thread.sleep(4_000)
        }
        Thread.sleep(4_000)
        capture("screen-map-ukraine.png")

        // 7. Offline address search from the downloaded file.
        enterSearchText("Київ")
        clickText("Знайти")
        waitFor(240_000, "search results") {
            device.findObjects(By.textContains("Київ")).any { it.className != "android.widget.EditText" }
        }
        Thread.sleep(2_000)
        capture("screen-search.png")

        // 7a. Exact house address from the offline address index.
        enterSearchText("Київ Хрещатик 22")
        clickText("Знайти")
        waitFor(240_000, "house address result") {
            device.findObjects(By.textContains("Хрещатик, 22"))
                .any { it.className != "android.widget.EditText" }
        }
        Thread.sleep(2_000)
        capture("screen-address.png")

        // 8. Offline place search: the word "аптека" finds pharmacies by category.
        enterSearchText("аптека")
        clickText("Знайти")
        val pharmacy = By.text(Pattern.compile(".*аптека.*", Pattern.CASE_INSENSITIVE))
        waitFor(240_000, "place results") {
            device.findObjects(pharmacy).any { it.className != "android.widget.EditText" }
        }
        Thread.sleep(2_000)
        capture("screen-pois.png")

        // 9. Start a trip from Kyiv to Nikopol and show air alerts in the
        // districts along the route (live data from alerts.in.ua).
        enterSearchText("Нікополь")
        clickText("Знайти")
        waitFor(240_000, "Nikopol search result") {
            device.findObjects(By.textContains("Нікополь")).any { it.className != "android.widget.EditText" }
        }
        Thread.sleep(1_000)
        val dest = device.findObjects(By.textContains("Нікополь"))
            .filter { it.className != "android.widget.EditText" && it.visibleBounds.width() > 0 }
            .minByOrNull { it.visibleBounds.top }
        assertTrue("Nikopol result not found", dest != null)
        dest!!.click()
        waitText("Почати навігацію", 300_000)

        // 9a. The route panel only informs about alert districts along the
        // route (live data from alerts.in.ua); the route itself stays the same.
        waitFor(240_000, "route panel alert info") {
            hasTextContains("Тривоги:") || hasText("Тривог на маршруті немає") ||
                hasTextContains("Тривог в Україні") || hasTextContains("Тривоги недоступні")
        }
        Thread.sleep(1_500)
        capture("screen-route.png")
        // 9a. Landscape: route variants sit side by side, the panel stays low.
        inLandscape("route") {
            waitText("Почати навігацію", 30_000)
            runCatching { waitFor(60_000, "map tiles in landscape (route)") { mapHasTiles() } }
            Thread.sleep(1_500)
            capture("screen-landscape-route.png")
        }
        waitText("Почати навігацію", 30_000)
        clickText("Почати навігацію")
        waitText("Навігація: Нікополь", 60_000)
        waitFor(90_000, "route alert status") {
            hasText("Ракетна небезпека") || hasText("Повітряна тривога") ||
                hasText("Тривог на маршруті немає") || hasTextContains("Тривоги недоступні")
        }
        Thread.sleep(2_000)
        capture("screen-alerts.png")

        // 10. Landscape orientation (phone on a car holder): the navigation
        // screen must fit: instructions, alert banner and buttons stay visible.
        inLandscape("navigation") {
            waitFor(30_000, "landscape navigation") {
                hasText("Навігація: Нікополь") && hasText("Завершити")
            }
            capture("screen-landscape.png")
        }
    }

    /**
     * Replaces the GPS and network providers with test providers that stay on
     * but never send a fix, so the app waits for a position like indoors.
     */
    private fun enableSilentLocationProviders() {
        shellOut("appops set com.android.shell android:mock_location allow")
        for (name in listOf("gps", "network")) {
            shellOut("cmd location providers add-test-provider $name")
            shellOut("cmd location providers set-test-provider-enabled $name true")
        }
    }

    /** Removes the silent test providers, so real GPS and network work again. */
    private fun restoreRealLocationProviders() {
        for (name in listOf("gps", "network")) {
            runCatching { shellOut("cmd location providers set-test-provider-enabled $name false") }
            runCatching { shellOut("cmd location providers remove-test-provider $name") }
        }
        runCatching { shellOut("appops set com.android.shell android:mock_location default") }
    }

    /** Turns the emulator to landscape, runs [block], then returns to portrait. */
    private fun inLandscape(what: String, block: () -> Unit) {
        try {
            shellOut("settings put system accelerometer_rotation 0")
            shellOut("settings put system user_rotation 1")
            waitFor(30_000, "landscape: $what") { device.displayWidth > device.displayHeight }
            Thread.sleep(3_000)
            block()
        } finally {
            // Back to portrait for the rest of the flow.
            shellOut("settings put system user_rotation 0")
            runCatching { waitFor(30_000, "portrait again") { device.displayHeight > device.displayWidth } }
            shellOut("settings put system accelerometer_rotation 1")
            Thread.sleep(3_000)
        }
    }

    /** Types [text] into the search field, replacing what is there. */
    private fun enterSearchText(text: String) {
        val field = device.findObject(By.clazz("android.widget.EditText"))
        assertTrue("search field not found", field != null)
        field!!.click()
        Thread.sleep(1_000)
        runCatching { field.setText(text) }
        Thread.sleep(800)
        val current = device.findObjects(By.clazz("android.widget.EditText"))
            .firstOrNull()?.text.orEmpty()
        if (current != text) {
            // Delete the old text with Backspace, then type with the instrumentation.
            repeat(current.length + 2) { shellOut("input keyevent 67") }
            Thread.sleep(400)
            instrumentation.sendStringSync(text)
            Thread.sleep(1_000)
        }
    }

    // ---- Helpers ----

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

    /**
     * Closes a system "isn't responding" dialog if the slow emulator shows one.
     * For the Pixel Launcher "Wait" only hides it for a moment, so close the
     * launcher instead: it does not belong to the app under test.
     */
    private fun dismissAnr() {
        repeat(3) {
            val title = device.findObjects(By.textContains("isn't responding")).firstOrNull() ?: return
            val buttonText = if (title.text.orEmpty().contains("Launcher")) "Close app" else "Wait"
            val button = device.findObject(By.text(buttonText)) ?: device.findObject(By.text("Wait"))
            runCatching { button?.click() }
            // Wait until the dialog is really gone before the next action.
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end &&
                device.findObjects(By.textContains("isn't responding")).isNotEmpty()
            ) {
                Thread.sleep(250)
            }
        }
    }

    private fun waitText(text: String, timeoutMs: Long) {
        waitFor(timeoutMs, "text '$text'") { hasText(text) }
    }

    /**
     * Taps "Завантажити" in the card titled [title] and waits until the download
     * is done. A scroll fling can consume the first tap, so the tap is repeated
     * when the download did not start.
     */
    private fun downloadFromCard(title: String, down: Boolean, timeoutMs: Long) {
        scrollToText(title, down = down)
        for (attempt in 0 until 3) {
            val button = findButtonBelow(title, "Завантажити")
            assertTrue("download button not found in '$title'", button != null)
            button!!.click()
            val started = runCatching {
                waitFor(15_000, "download start in '$title'") {
                    hasTextContains("Завантаження:") ||
                        nodeBelow(title, "Завантажено · перевірено") != null ||
                        nodeBelow(title, "Помилка") != null
                }
            }.isSuccess
            if (started) break
            scrollToText(title, down = down)
        }
        waitCardDownloaded(title, timeoutMs)
    }

    /**
     * Waits until the card with [title] itself shows "Завантажено · перевірено".
     * The nearest status line under the title belongs to that card, so other
     * cards below it cannot pass the check early.
     */
    private fun waitCardDownloaded(title: String, timeoutMs: Long) {
        waitFor(timeoutMs, "'Завантажено · перевірено' in '$title'") {
            val label = device.findObjects(By.text(title))
                .filter { it.visibleBounds.width() > 0 }
                .minByOrNull { it.visibleBounds.top } ?: return@waitFor false
            val top = label.visibleBounds.bottom
            val statuses = ArrayList<UiObject2>()
            statuses += device.findObjects(By.textContains("Завантаж"))
            statuses += device.findObjects(By.textContains("Не завантажено"))
            statuses += device.findObjects(By.textContains("Помилка"))
            val nearest = statuses
                .filter { it.visibleBounds.width() > 0 }
                .filter { it.visibleBounds.top >= top && it.visibleBounds.top <= top + 900 }
                .minByOrNull { it.visibleBounds.top }
            nearest?.text == "Завантажено · перевірено"
        }
    }

    /** The node with [text] that belongs to the card titled [title]. */
    private fun nodeBelow(title: String, text: String): UiObject2? = try {
        val titles = device.findObjects(By.text(title)).filter { it.visibleBounds.width() > 0 }
        val label = titles.minByOrNull { it.visibleBounds.top } ?: return null
        val top = label.visibleBounds.bottom
        device.findObjects(By.text(text))
            .filter { it.visibleBounds.width() > 0 }
            .filter { it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
            .filter { it.visibleBounds.top >= top && it.visibleBounds.top <= top + 900 }
            .minByOrNull { it.visibleBounds.top }
    } catch (_: Throwable) {
        // The dialog is being redrawn (download progress): retry on the next attempt.
        null
    }

    private fun clickText(text: String) {
        val end = System.currentTimeMillis() + 30_000
        var attempts = 0
        while (System.currentTimeMillis() < end) {
            dismissAnr()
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

    /** Opens the region picker in the maps dialog and picks one region. */
    private fun selectRegion(name: String) = selectRegions(name)

    /** Opens the region picker and picks several regions, then closes the list. */
    private fun selectRegions(vararg names: String) {
        val picker = device.findObjects(By.text(Pattern.compile("^Регіон:.*")))
            .firstOrNull { it.isEnabled && it.visibleBounds.width() > 0 }
        assertTrue("region picker not found", picker != null)
        picker!!.click()
        Thread.sleep(800)
        // Start from an empty selection so the test controls the exact region set.
        findTextScrolling("Очистити вибір", down = false)?.click()
        Thread.sleep(600)
        for (name in names) {
            val pattern = Pattern.compile("^" + Pattern.quote(name) + "( ✓)?$")
            var node: UiObject2? = null
            for (attempt in 0 until 16) {
                node = device.findObjects(By.text(pattern))
                    .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
                if (node != null) break
                scrollDialog(down = true)
                Thread.sleep(500)
            }
            if (node == null) {
                for (attempt in 0 until 20) {
                    scrollDialog(down = false)
                    Thread.sleep(350)
                    node = device.findObjects(By.text(pattern))
                        .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
                    if (node != null) break
                }
            }
            assertTrue("region '$name' not found", node != null)
            node!!.click()
            Thread.sleep(700)
        }
        val done = findTextScrolling("Готово", down = false)
        assertTrue("region picker done button not found", done != null)
        done!!.click()
        Thread.sleep(800)
    }

    private fun findTextScrolling(text: String, down: Boolean): UiObject2? {
        for (attempt in 0 until 24) {
            dismissAnr()
            val node = device.findObjects(By.text(text))
                .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
            if (node != null) return node
            scrollDialog(down)
            Thread.sleep(400)
        }
        return null
    }

    /** The button with [buttonText] that belongs to the row titled [title]. */
    private fun findButtonBelow(title: String, buttonText: String): UiObject2? {
        repeat(6) { attempt ->
            nodeBelow(title, buttonText)?.let { return it }
            val titleVisible = device.findObjects(By.text(title))
                .any { it.visibleBounds.width() > 0 && it.visibleBounds.bottom in 0..device.displayHeight }
            if (!titleVisible && attempt > 0) {
                // Title may be scrolled off the top: look above.
                scrollDialog(down = false)
            } else {
                scrollDialog(down = true)
            }
            Thread.sleep(700)
        }
        return null
    }

    private fun scrollToText(text: String, down: Boolean) {
        repeat(8) {
            // A slow emulator can show an "isn't responding" dialog over the app.
            dismissAnr()
            val node = device.findObjects(By.text(text))
                .firstOrNull { it.visibleBounds.width() > 0 && it.visibleBounds.top >= 0 && it.visibleBounds.bottom <= device.displayHeight }
            if (node != null) return
            scrollDialog(down)
            Thread.sleep(700)
        }
        throw AssertionError("Text '$text' not visible after scrolling")
    }

    private fun scrollDialog(down: Boolean) {
        dismissAnr()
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

    /** Two-finger pinch gesture on the map at ([cx], [cy]): [from] spread -> [to] spread. */
    private fun pinch(cx: Int, cy: Int, from: Float, to: Float) {
        val t0 = android.os.SystemClock.uptimeMillis()
        val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun coords(dx: Float) = Array(2) { i ->
            MotionEvent.PointerCoords().apply {
                x = cx + if (i == 0) -dx else dx
                y = cy.toFloat()
                pressure = 1f
                size = 1f
            }
        }
        val automation = instrumentation.uiAutomation
        automation.injectInputEvent(
            MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 1, arrayOf(props[0]), coords(from).copyOf(1), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0),
            true
        )
        automation.injectInputEvent(
            MotionEvent.obtain(t0, t0, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords(from), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0),
            true
        )
        val steps = 12
        for (s in 1..steps) {
            val t = android.os.SystemClock.uptimeMillis()
            val dx = from + (to - from) * s / steps
            automation.injectInputEvent(
                MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, 2, props, coords(dx), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0),
                true
            )
            Thread.sleep(30)
        }
        val tUp = android.os.SystemClock.uptimeMillis()
        automation.injectInputEvent(
            MotionEvent.obtain(t0, tUp, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords(to), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0),
            true
        )
        automation.injectInputEvent(
            MotionEvent.obtain(t0, tUp, MotionEvent.ACTION_UP, 1, arrayOf(props[0]), coords(to).copyOf(1), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0),
            true
        )
    }

    /**
     * Stops the app under test. In the release run the driver app has its own
     * process, so "am force-stop" stops only FreeNavUa. In the debug run the test
     * runner shares the app process and "am force-stop" would kill the test too,
     * so close the app's activities instead.
     */
    private fun stopApp() {
        if (Application.getProcessName() == APP_PACKAGE) {
            instrumentation.runOnMainSync {
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                for (stage in listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.CREATED)) {
                    monitor.getActivitiesInStage(stage).toList().forEach { it.finish() }
                }
            }
            Thread.sleep(1_500)
        } else {
            shellOut("am force-stop $APP_PACKAGE")
            Thread.sleep(2_000)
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

    /** Saves a screenshot on the emulator so the workflow can pull it and show it. */
    private fun capture(name: String) {
        val pfd = instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private companion object {
        const val APP_PACKAGE = "ua.freenav.app"
    }
}
