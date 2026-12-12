import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "me.proctor.shieldplayer"
    compileSdk = 37

    defaultConfig {
        applicationId = "me.proctor.shieldplayer"
        minSdk = 26 // java.time for guide math; the Shield on Android TV 11 is API 30
        targetSdk = 37
        versionCode = 40
        versionName = "1.29.0"
    }

    // Release signing key lives OUTSIDE the repo (never commit it). Path: ~/Documents/cats-eye-signing/keystore.properties
    val signingProps = Properties()
    val signingFile = file(System.getProperty("user.home") + "/Documents/cats-eye-signing/keystore.properties")
    if (signingFile.exists()) signingFile.inputStream().use { signingProps.load(it) }
    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // The debug demo clip is read through a file descriptor, which needs it stored uncompressed.
        noCompress += listOf("ts", "mkv")
    }

    testOptions {
        // Robolectric reads the merged resources and the debug demo art (app/src/debug/assets).
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", "true")
            it.systemProperty("catseye.previews", rootDir.resolve("previews/1.17").absolutePath)
            it.maxHeapSize = "2g"
            // 1.17 integration: the Robolectric screen tests leak app state between classes in one JVM (after
            // gc-fix's GcShotsTest, every later screen test failed in a full run and passed alone). A fresh JVM per
            // test class keeps each one honest.
            it.forkEvery = 1
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // 1.29: software DTS, AC3, EAC3 and TrueHD (FFmpeg, LGPL), used only when passthrough can't take the format.
    implementation(project(":ffmpeg-decoder"))

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    testImplementation("junit:junit:4.13.2")
    // 1.17: JVM screenshots of each Look (Robolectric native graphics + Roborazzi). Test classpath only: nothing
    // here reaches the debug or release APK.
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.79.0")

    constraints {
        // media3 pulls in guava 33.3.1-android, which has GHSA-xxph-c9ww-hj94 (CVE-2026-102554, deserialization
        // memory exhaustion, fixed in 33.7.2). This raises the floor wherever guava resolves.
        implementation("com.google.guava:guava:33.7.2-android") {
            because("GHSA-xxph-c9ww-hj94 is fixed in 33.7.2")
        }
    }
}
