plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ua.freenav.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "ua.freenav.app"
        minSdk = 29
        targetSdk = 35
        versionCode = (project.findProperty("versionCode") as? String)?.toIntOrNull() ?: 66
        versionName = (project.findProperty("versionName") as? String) ?: "0.23.30"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Base URL of the data server: -PdataUrl=https://example.org/freenav
        val dataUrl = (project.findProperty("dataUrl") as? String?)?.trim().orEmpty()
        buildConfigField("String", "DATA_URL", "\"${dataUrl.replace("\"", "")}\"")
        ndk {
            // Real phones only; keeps the APK smaller.
            // -Pabi=arm64-v8a builds an APK for 64-bit phones only (smaller download).
            val abi = (project.findProperty("abi") as String?)?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")
            abiFilters += abi
        }
    }

    signingConfigs {
        create("stable") {
            // The same key is used on every CI run, so updates install over the old app.
            storeFile = rootProject.file("keystore/freenav-release.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    androidResources {
        // MapLibre reads sprites, fonts and style JSON from APK assets by random access;
        // compressed assets fail with "Could not read asset", so store them uncompressed.
        noCompress += listOf("pbf", "json")
    }

    sourceSets {
        // One shared UiAutomator smoke flow for both the debug and release emulator runs.
        getByName("androidTest").java.srcDir(rootProject.file("smoke-test/src"))
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Multi-backend build: Vulkan when it works, OpenGL on devices and emulators where it does not.
    implementation("org.maplibre.gl:android-sdk-vulkan-opengl:13.8.1")
    implementation("androidx.car.app:app:1.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
