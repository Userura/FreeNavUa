plugins {
    id("com.android.test")
    id("org.jetbrains.kotlin.android")
}

// Standalone UiAutomator test APK: it bundles its own libraries, so it can drive
// the minified release APK (which no longer contains kotlin-stdlib class names).
android {
    namespace = "ua.freenav.app.releasetest"
    compileSdk = 35

    defaultConfig {
        minSdk = 29
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"
    targetVariant = "debug"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.test:runner:1.6.2")
    implementation("androidx.test:rules:1.6.1")
    implementation("androidx.test:core:1.6.1")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
