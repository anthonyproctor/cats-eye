package me.proctor.shieldplayer

/**
 * 1.21 "runs well on cheap boxes": the codec check. A Fire TV Stick or a cheap Google TV box may have no decoder for
 * a stream's video (HEVC or AV1 on an older stick, 4K on a 1080p-only decoder, 10-bit HDR). Media3's track selector
 * already picks a variant this TV can decode when the source offers several (HLS); when none can be decoded it used to
 * try anyway, and the viewer saw a black screen while the decoder failed and the live player retried it. Now the
 * player stops and says so in plain words. Pure, unit tested (VideoSupportTest).
 */
object VideoSupport {
    /**
     * One video track the stream offers: its MIME type, height, and Media3's support level for it on this TV
     * ([HANDLED], [EXCEEDS]: a decoder exists but declares less than the stream asks for, or less: no decoder).
     */
    data class Track(val mime: String?, val height: Int, val support: Int)

    // C.FORMAT_HANDLED and C.FORMAT_EXCEEDS_CAPABILITIES, kept as numbers so this stays pure.
    const val HANDLED = 4
    const val EXCEEDS = 3

    /**
     * Review 1.21 B1: before playing, "exceeds capabilities" counts as playable ([allowExceeds] true): TV decoders
     * often under-declare their level or frame rate, and Media3 plays such tracks anyway (1.20 did). Only after the
     * decoder has really failed does the strict check ([allowExceeds] false) decide.
     */
    fun playable(t: Track, allowExceeds: Boolean) = t.support == HANDLED || (allowExceeds && t.support == EXCEEDS)

    /** A short codec name: "HEVC", "AV1", "H.264". */
    fun name(mime: String?): String = when (mime?.lowercase()) {
        null, "" -> "unknown"
        "video/hevc" -> "HEVC"
        "video/avc" -> "H.264"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/dolby-vision" -> "Dolby Vision"
        "video/mpeg2" -> "MPEG-2"
        else -> mime.substringAfter('/').removePrefix("x-").uppercase()
    }

    private fun label(t: Track) = name(t.mime) + when {
        t.height >= 4000 -> " 8K"
        t.height >= 2000 -> " 4K"
        t.height >= 1400 -> " 1440p"
        t.height >= 1000 -> " 1080p"
        t.height >= 700 -> " 720p"
        else -> ""
    }

    /**
     * The viewer's message when the stream has video and none of it can play here, else null (one can, or no video).
     * [live]: a channel can try another feed or channel; a movie or episode can only try another version.
     */
    fun unsupported(tracks: List<Track>, allowExceeds: Boolean, live: Boolean): Friendly? {
        if (tracks.isEmpty() || tracks.any { playable(it, allowExceeds) }) return null
        val what = tracks.sortedBy { it.height }.map { label(it) }.distinct().take(2).joinToString(" or ")
        val next = if (live) "Try another feed or channel, or a lower quality version." else "Try another version of this title if there is one."
        return Friendly(ErrorKind.PLAYBACK, TITLE, "It's $what, and this TV has no decoder for it. $next", "Try again")
    }

    private const val TITLE = "This TV can't play this video"
    /** 1.48: whether an error is the one above. */
    fun isUnsupported(f: Friendly?): Boolean = f?.title == TITLE

    /** Errors from the decoder itself (not the network): don't retry these in a loop when the format can't play here. */
    fun isDecoderError(code: Int): Boolean = code in DECODER_CODES

    // PlaybackException codes, kept as numbers so this stays pure: DECODER_INIT_FAILED 4001, DECODER_QUERY_FAILED 4002,
    // DECODING_FAILED 4003, DECODING_FORMAT_EXCEEDS_CAPABILITIES 4004, DECODING_FORMAT_UNSUPPORTED 4005.
    private val DECODER_CODES = setOf(4001, 4002, 4004, 4005)
}
