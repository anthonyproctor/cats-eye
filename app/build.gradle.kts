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
        versionCode = 17
        versionName = "1.16.2"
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

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    testImplementation("junit:junit:4.13.2")

    constraints {
        // media3 pulls in guava 33.3.1-android, which has GHSA-xxph-c9ww-hj94 (CVE-2026-102554, deserialization
        // memory exhaustion, fixed in 33.7.2). This raises the floor wherever guava resolves.
        implementation("com.google.guava:guava:33.7.2-android") {
            because("GHSA-xxph-c9ww-hj94 is fixed in 33.7.2")
        }
    }
}
