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
        versionCode = 80
        versionName = "1.51.0"
        // 1.50 Google Drive: the app ID lives OUTSIDE the repo (never commit it, never print it), and goes into a build only
        // when that build asks for it with -PcatseyeGoogle=on. Every other build, and every test, has it empty, which hides
        // everything about Google. scripts/google_id.py checks the repo and each APK.
        val google = Properties()
        if (providers.gradleProperty("catseyeGoogle").orNull == "on") {
            // By what would really run, not by what was typed: a short name or "check" brings tests in too.
            gradle.taskGraph.whenReady {
                if (allTasks.any { it is Test || it.name.startsWith("connected") || it.name.endsWith("DeviceAndroidTest") || it.name.startsWith("deviceCheck") })
                    throw GradleException("Tests never run with the Google app ID: leave out -PcatseyeGoogle=on")
            }
            val f = file(System.getProperty("user.home") + "/.config/cats-eye/google-oauth.properties")
            if (f.exists()) f.inputStream().use { google.load(it) } else logger.warn("No Google app ID file: this build has no Google Drive")
        }
        for ((field, key) in listOf("GOOGLE_ID" to "id", "GOOGLE_SECRET" to "secret")) {
            val v = google.getProperty(key).orEmpty().trim()
            if (!v.matches(Regex("[A-Za-z0-9._-]*"))) throw GradleException("google-oauth.properties: \"$key\" doesn't look right (value not shown)")
            buildConfigField("String", field, "\"$v\"")
        }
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
        // 1.50: a build for the house says so wherever its version shows (Settings > About, the hub's device list).
        if (providers.gradleProperty("catseyeGoogle").orNull == "on") configureEach { versionNameSuffix = "-house" }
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
