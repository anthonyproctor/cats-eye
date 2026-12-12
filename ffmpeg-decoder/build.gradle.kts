// 1.29: Media3's FFmpeg audio decoder, so DTS (and AC3, EAC3, TrueHD when the TV or receiver doesn't take them as
// passthrough) plays as PCM through Cats Eye's own audio sink. Media3 doesn't publish this module to Maven; the Java
// here is Media3 1.11.1's own, unchanged, and the native library is built by scripts/build_ffmpeg_decoder.sh.
// See README.md here for versions, the decoder list, the license and the checksums.
plugins {
    id("com.android.library")
}

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.txt")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Must match the app's Media3 version exactly: the renderer is built against Media3's unstable API.
    val media3 = "1.11.1"
    api("androidx.media3:media3-decoder:$media3")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.annotation:annotation:1.6.0")
    compileOnly("org.checkerframework:checker-qual:3.43.0")
}
