package ua.freenav.app.releasetest

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import ua.freenav.app.smoke.SmokeTestBase

/** Smoke test for the published release APK; the flow lives in [SmokeTestBase]. */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest : SmokeTestBase()
