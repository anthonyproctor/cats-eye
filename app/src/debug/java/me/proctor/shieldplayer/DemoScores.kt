package me.proctor.shieldplayer

/** Debug builds: demo-public's made-up games are the preview's (src/main preview/PreviewScores). */
object DemoScores {
    /** When the made-up NFL game kicked off (DemoFantasy times its made-up fantasy week from it). */
    var kickMs: Long
        get() = me.proctor.shieldplayer.preview.PreviewScores.kickMs
        set(v) { me.proctor.shieldplayer.preview.PreviewScores.kickMs = v }
    fun install() = me.proctor.shieldplayer.preview.PreviewScores.install()
    fun answer(url: String): String? = me.proctor.shieldplayer.preview.PreviewScores.answer(url)
}
