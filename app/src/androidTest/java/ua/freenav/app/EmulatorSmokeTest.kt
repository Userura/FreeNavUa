package ua.freenav.app

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end smoke test on an Android emulator:
 * starts the app, checks the data server, downloads the search data and the map
 * from GitHub, checks their SHA-256, then searches an address offline.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorSmokeTest {

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchCheckUpdatesDownloadMapAndSearch() {
        try {
            runFlow()
        } catch (e: Throwable) {
            capture("screen-fail.png")
            throw e
        }
    }

    private fun runFlow() {
        // 1. The main screen is shown. A clean install has no map yet.
        compose.waitUntil(60_000) { hasTag("open_maps_btn") }
        compose.waitUntil(30_000) { hasText("Карту України не завантажено") }
        compose.onNodeWithText("Карту України не завантажено").assertIsDisplayed()
        capture("screen-start.png")

        // 2. Open the maps dialog and load the manifest from GitHub.
        compose.onNodeWithTag("download_maps_btn").performClick()
        compose.waitUntil(30_000) { hasTag("check_updates_btn") }
        compose.onNodeWithTag("check_updates_btn").performClick()
        compose.waitUntil(120_000) { hasTag("download_map") && hasTag("download_places") }

        // 3. Download and verify the address search data (12 MB).
        compose.onNodeWithTag("download_places").performScrollTo().performClick()
        waitForStatus("places", "Завантажено · перевірено", 300_000)

        // 4. Download and verify the map (163 MB). After that mapReady is true.
        compose.onNodeWithTag("download_map").performScrollTo().performClick()
        waitForStatus("map", "Завантажено · перевірено", 480_000)
        capture("screen-dialog.png")

        // 5. Close the dialog: the "map not loaded" card must disappear.
        compose.onNodeWithTag("close_maps_btn").performClick()
        compose.waitUntil(30_000) { !hasText("Карту України не завантажено") }
        compose.waitUntil(30_000) { hasText("Карти: завантажено · керувати") }
        Thread.sleep(30_000) // let MapLibre load the style and draw tiles (slow without a GPU)
        capture("screen-map.png")

        // 6. Offline address search from the downloaded file.
        compose.onNodeWithTag("search_field").performTextInput("Київ")
        compose.onNodeWithTag("search_btn").performClick()
        compose.waitUntil(60_000) { hasTag("search_result_0") }
        Thread.sleep(2_000)
        capture("screen-search.png")
    }

    private fun hasTag(tag: String): Boolean =
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun nodeText(tag: String): String {
        val config = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.config
            ?: return ""
        return config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
    }

    private fun waitForStatus(id: String, expected: String, timeoutMs: Long) {
        compose.waitUntil(timeoutMs) { nodeText("status_$id") == expected }
    }

    /** Saves a screenshot on the emulator so the workflow can pull it and show it. */
    private fun capture(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /data/local/tmp/$name")
            .close()
    }
}
