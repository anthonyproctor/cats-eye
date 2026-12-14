package me.proctor.shieldplayer

/**
 * 1.35 multiview (second opinion 3): before tile B asks the hub for a login (which may bump another TV), check on this
 * TV that a second hardware video decoder actually starts for tile A's format, beside the one tile A is using. It
 * configures a real decoder on a placeholder surface (an ImageReader, nothing on screen), starts it, and releases it
 * at once. Local only: no network, nothing logged but the decoder's name and the answer.
 */
object DecoderProbe {
    data class Format(val mime: String, val width: Int, val height: Int)

    sealed interface Answer {
        data class Ok(val decoder: String) : Answer
        /** No hardware decoder for this format, or every one refused to start (instances used up). */
        data class No(val tried: List<String>) : Answer
    }

    /** The device's decoders, a fake in tests. */
    interface Codecs {
        /** Hardware decoders for [f]'s MIME type that support its size, best first. */
        fun hardware(f: Format): List<String>
        /** Configures and starts [name] for [f] on a placeholder surface, then releases it. True if it started. */
        fun tryStart(name: String, f: Format): Boolean
    }

    /** What a live sports channel almost always is: probed when tile A's format isn't known yet. */
    val DEFAULT = Format("video/avc", 1920, 1080)

    /** Tile A's format, or [DEFAULT] when it has no video format yet (or an odd one). */
    fun probe(tileA: Format?, codecs: Codecs): Answer {
        val f = tileA?.takeIf { it.width > 0 && it.height > 0 && it.mime.startsWith("video/") } ?: DEFAULT
        val tried = ArrayList<String>()
        for (name in codecs.hardware(f)) {
            tried += name
            if (runCatching { codecs.tryStart(name, f) }.getOrDefault(false)) return Answer.Ok(name)
        }
        return Answer.No(tried)
    }

    /** The real decoders. Software decoders (Android's own c2.android / OMX.google ones) never count. */
    object Device : Codecs {
        private fun isHardware(info: android.media.MediaCodecInfo): Boolean =
            if (android.os.Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated && !info.isAlias
            else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

        override fun hardware(f: Format): List<String> = runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && isHardware(it) && it.supportedTypes.any { t -> t.equals(f.mime, ignoreCase = true) } }
                .filter { info ->
                    runCatching { info.getCapabilitiesForType(f.mime).videoCapabilities?.isSizeSupported(f.width, f.height) ?: true }.getOrDefault(true)
                }
                .map { it.name }
        }.getOrDefault(emptyList())

        override fun tryStart(name: String, f: Format): Boolean {
            var codec: android.media.MediaCodec? = null
            val reader = android.media.ImageReader.newInstance(f.width.coerceAtMost(3840), f.height.coerceAtMost(2160), android.graphics.ImageFormat.PRIVATE, 2)
            return try {
                codec = android.media.MediaCodec.createByCodecName(name)
                codec.configure(android.media.MediaFormat.createVideoFormat(f.mime, f.width, f.height), reader.surface, null, 0)
                codec.start()
                true
            } catch (e: Exception) {
                ErrorLog.add("decoder-probe", name + ": " + e.javaClass.simpleName)
                false
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { reader.close() }
            }
        }
    }
}
