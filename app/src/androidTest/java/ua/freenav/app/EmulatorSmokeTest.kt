package ua.freenav.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import ua.freenav.app.smoke.SmokeTestBase

/** Smoke test for the debug build on the emulator; the flow lives in [SmokeTestBase]. */
@RunWith(AndroidJUnit4::class)
class EmulatorSmokeTest : SmokeTestBase()
