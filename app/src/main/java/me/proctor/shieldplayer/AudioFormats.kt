package me.proctor.shieldplayer

/**
 * Living room 1.17 #6: a title whose only audio this TV can't play (no decoder here and no passthrough to the TV or
 * receiver) used to play silent with "Only one audio track". The Shield has no Dolby or DTS decoder of its own
 * (its codec list has AAC, MP3, Opus, Vorbis, FLAC and raw PCM); those formats play only as passthrough, which the
 * player already prefers when the HDMI sink reports it. When neither works, the viewer is told which format.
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
