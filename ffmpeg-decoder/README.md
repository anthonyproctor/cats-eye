# ffmpeg-decoder (1.29)

Software audio decoding for formats the TV can't take as passthrough and the device has no decoder for: DTS (core
of DTS, DTS-HD and DTS Express), AC3, EAC3 (including the EAC3 under Atmos) and Dolby TrueHD. It's Media3's own FFmpeg
audio renderer. Media3 doesn't publish it to Maven, so it's built here.

How the player uses it: `renderersWithDelay` (PlayerTools.kt) turns it on with `EXTENSION_RENDERER_MODE_ON`, which
puts it after the MediaCodec audio renderer. Passthrough always wins when the sink takes the format; FFmpeg decodes
only what nothing ahead of it can play. Its PCM goes through the same audio sink, so the lip sync delay
(`DelayAudioProcessor`) still applies. `Release129Test` checks the order, the shared sink and the selection rule.

## What's in here

| Part | Source | License |
|---|---|---|
| `src/main/java/androidx/media3/decoder/ffmpeg/*.java` | Media3 1.11.1 (`androidx/media`, tag `1.11.1`, commit `8c6678b6`), `libraries/decoder_ffmpeg`, unchanged. The video renderer is left out. | Apache 2.0 (`licenses/Media3-Apache-2.0.txt`) |
| `src/main/jniLibs/*/libffmpegJNI.so` | Media3's `ffmpeg_jni.cc` linked with FFmpeg's libavcodec, libavutil and libswresample | FFmpeg: LGPL 2.1 or later (`licenses/FFmpeg-LGPL-2.1.txt`, also shipped in the APK under `assets/licenses/`) |

FFmpeg: `release/6.0` (6.0.2), commit `573f2b81ebd97da81def2ba762e81b0328547004`, the version Media3 recommends.
Configured LGPL only (no `--enable-gpl`, no `--enable-nonfree`; the build script checks `config.h`), with everything
off except the decoders `ac3 eac3 dca truehd` and swresample. No demuxers, no network, no programs.

Built with Android NDK r28c (28.2.13676358), API 26, for arm64-v8a and armeabi-v7a, 16 KB page aligned, stripped,
only `JNI_OnLoad` exported. Devices with other ABIs (x86 emulators) simply don't get the software decoder.

| ABI | Size | SHA-256 |
|---|---|---|
| arm64-v8a | 1,127,400 bytes | `e28a96b32473c6a7cf318c45977b2cc555fd27a97aee04668b2e938fd9945a8d` |
| armeabi-v7a | 1,019,672 bytes | `773760a249a7162119a408898601457c94358cccd0cecff3472ed38ba2cd908f` |

## Rebuilding

`scripts/build_ffmpeg_decoder.sh` fetches the pinned Media3 and FFmpeg sources, checks that the Java here matches
Media3 byte for byte, builds both ABIs and writes the `.so` files here. Run it to change FFmpeg or the decoder list,
then update this file. Anyone who wants to swap in their own FFmpeg (the LGPL's relinking right) can point the script
at a different FFmpeg checkout and rebuild; everything else in Cats Eye is open source too.

When Media3 moves past 1.11.1, update the Java from the new tag, the pin in the script and `ffmpeg-decoder/build.gradle.kts`,
and rebuild the `.so` files with it.
