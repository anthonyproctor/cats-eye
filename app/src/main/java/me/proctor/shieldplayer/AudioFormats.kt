package me.proctor.shieldplayer

/**
 * Living room 1.17 #6: a title whose only audio this TV can't play (no decoder here and no passthrough to the TV or
 * receiver) used to play silent with "Only one audio track". The Shield has no Dolby or DTS decoder of its own
 * (its codec list has AAC, MP3, Opus, Vorbis, FLAC and raw PCM); those formats play only as passthrough, which the
 * player already prefers when the HDMI sink reports it. When neither works, the viewer is told which format.
 * 1.29: Cats Eye now carries a software decoder for DTS, AC3, EAC3 and TrueHD (ffmpeg-decoder), used when passthrough
 * can't take them, so the message is left for formats nothing here plays (AC4, DTS:X).
 */
object AudioFormats {
    /** A short, plain name for an audio MIME type ("EAC3", "DTS"). */
    fun name(mime: String?): String = when (mime?.lowercase()) {
        null, "" -> "unknown"
        "audio/ac3" -> "AC3"
        "audio/eac3" -> "EAC3"
        "audio/eac3-joc" -> "EAC3 Atmos"
        "audio/ac4" -> "AC4"
        "audio/true-hd" -> "TrueHD"
        "audio/vnd.dts" -> "DTS"
        "audio/vnd.dts.hd" -> "DTS-HD"
        "audio/vnd.dts.hd;profile=lbr" -> "DTS Express"
        "audio/vnd.dts.uhd;profile=p2" -> "DTS:X"
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/mpeg-l2" -> "MP2"
        "audio/raw" -> "PCM"
        else -> mime.substringAfter('/').substringBefore(';').removePrefix("vnd.").removePrefix("x-").uppercase()
    }

    /** The message to show for these audio tracks ((mime, supported) each), or null when one can play or there are none. */
    fun unsupported(tracks: List<Pair<String?, Boolean>>): String? {
        if (tracks.isEmpty() || tracks.any { it.second }) return null
        val names = tracks.map { name(it.first) }.distinct()
        return "Audio format not supported (${names.joinToString(", ")})"
    }
}

/** 1.22: the HDMI sink's audio encodings (AudioFormat.ENCODING_*) as short names, for the problem log. Pure. */
object AudioCaps {
    fun name(enc: Int): String = when (enc) {
        2, 3, 4, 21, 22 -> "PCM"
        5 -> "AC3"
        6 -> "EAC3"
        18 -> "EAC3 Atmos"
        7 -> "DTS"
        8 -> "DTS-HD"
        14 -> "TrueHD"
        17 -> "AC4"
        else -> "enc $enc"
    }
    fun names(enc: IntArray): String = enc.map { name(it) }.distinct().joinToString(", ").ifEmpty { "none" }
}
