plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Small driver app with its UiAutomator smoke test. It has its own unminified
// libraries, so the test can drive the published (minified) release APK of FreeNavUa.
android {
    namespace = "ua.freenav.app.releasetest"
    compileSdk = 35

    defaultConfig {
        applicationId = "ua.freenav.app.releasetest"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        // One shared UiAutomator smoke flow for both the debug and release emulator runs.
        getByName("androidTest").java.srcDir(rootProject.file("smoke-test/src"))
    }
}

dependencies {
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
