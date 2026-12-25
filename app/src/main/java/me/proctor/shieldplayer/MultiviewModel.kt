package me.proctor.shieldplayer

/*
 * 1.36 multiview screens (docs/design/spec.md "1.36"): the pure parts, unit tested without a TV. The layout boxes,
 * the swap state machine, the key map and the "still watching both?" idle guard.
 */

/**
 * 1.36: while two games play both players send PCM only (PcmGate), so surround passthrough is off. Settings > Audio
 * says so in one quiet line; null with one game (or while side by side is still starting: the gate is set already).
 */
object MultiviewAudio {
    const val SURROUND_OFF = "Surround is off while two games play side by side."
    fun settingsNote(mvState: String): String? = if (mvState == "one") null else SURROUND_OFF
}

/** The size targets as boxes, for any screen size in dp or px (spec.md 1.36; 960 x 540 dp canvas). */
object MultiviewLayout {
    data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
        val right get() = x + w
        val bottom get() = y + h
        fun overlaps(o: Box) = x < o.right - 0.01f && o.x < right - 0.01f && y < o.bottom - 0.01f && o.y < bottom - 0.01f
    }
    /** Two equal 16:9 tiles with a 20 dp gap (on 960 dp), edge to edge, centered vertically. */
    data class Tiles(val left: Box, val right: Box)
    /** The L with the inset: the heard game big, the column, the strip and the other game in the free corner. */
    data class L(val big: Box, val column: Box, val strip: Box, val inset: Box) {
        fun blackShare(w: Float, h: Float) = 1f - (big.w * big.h + column.w * column.h + strip.w * strip.h + inset.w * inset.h) / (w * h)
    }

    const val GAP_DP = 20f
    const val CANVAS_W = 960f
    /** Design pass 1.36: the tiles, their labels and the hint bar sit inside the 40 dp side safe area. */
    const val SAFE_DP = 40f

    fun tiles(w: Float, h: Float): Tiles {
        val gap = w * GAP_DP / CANVAS_W
        val safe = w * SAFE_DP / CANVAS_W
        val tw = (w - 2 * safe - gap) / 2f
        val th = tw * 9f / 16f
        val y = (h - th) / 2f
        return Tiles(Box(safe, y, tw, th), Box(safe + tw + gap, y, tw, th))
    }

    fun l(w: Float, h: Float): L {
        val sq = me.proctor.shieldplayer.game.CompanionLayout.squeeze(w, h)
        val v = sq.video
        return L(Box(v.x, v.y, v.w, v.h), Box(v.w, 0f, w - v.w, v.h), Box(0f, v.h, v.w, h - v.h), Box(v.w, v.h, w - v.w, h - v.h))
    }
}

/**
 * Which tile is heard, which player draws into which of the two fixed views, and the layout. Second opinion 9: two
 * fixed views ([P] the big or left one, [S] the inset or right one) that are never re-laid out by a swap; a swap in
 * the L retargets the two players' outputs between them. Tiles 0 (A, the game they started on) and 1 (B).
 *
 * Invariants (SwapControllerTest): exactly one heard tile; volumes are exactly {1, 0}; the companion is bound to the
 * heard tile; in the L the heard tile is in the big view.
 */
class SwapController {
    enum class Mode { TILES, L }

    var mode = Mode.TILES; private set
    var heard = 0; private set
    /** views[0]: the tile drawn in P (left / big); views[1]: in S (right / inset). */
    private val views = intArrayOf(0, 1)
    var swaps = 0; private set
    var retargets = 0; private set

    fun tileIn(view: Int) = views[view]
    fun viewOf(tile: Int) = if (views[0] == tile) 0 else 1
    fun volume(tile: Int) = if (tile == heard) 1f else 0f
    /** The companion follows the heard tile. */
    val companionTile get() = heard

    /** What a change asks the screen to do: move the players between the views, and/or lay the views out again. */
    data class Effect(val retarget: Boolean, val relayout: Boolean)

    private fun retarget(): Effect { views[0] = views[1].also { views[1] = views[0] }; retargets++; return Effect(retarget = true, relayout = false) }

    /** Play/Pause. Tiles: sound and the companion move, the tiles stay. L: the other game goes big too. */
    fun swap(): Effect {
        swaps++
        heard = 1 - heard
        return if (mode == Mode.L) retarget() else Effect(false, false)
    }

    /** Left / Right with two tiles: hear the tile in that view. A swap when it changes. */
    fun hearView(view: Int): Effect? {
        if (mode != Mode.TILES) return null
        val t = views[view]
        if (t == heard) return null
        return swap()
    }

    fun openCompanion(): Effect {
        if (mode == Mode.L) return Effect(false, false)
        mode = Mode.L
        return if (views[0] != heard) retarget().copy(relayout = true) else Effect(false, true)
    }

    fun closeCompanion(): Effect {
        if (mode == Mode.TILES) return Effect(false, false)
        mode = Mode.TILES
        return Effect(false, true)
    }

    /** One game left (Back, Just this game, a revoke): [keep] is heard and drawn in P. */
    fun collapse(keep: Int): Effect {
        heard = keep
        mode = Mode.TILES
        return if (views[0] != keep) retarget().copy(relayout = true) else Effect(false, true)
    }

    fun check() {
        check(heard == 0 || heard == 1)
        check(volume(0) + volume(1) == 1f && (volume(0) == 0f || volume(0) == 1f))
        check(views[0] != views[1])
        if (mode == Mode.L) check(views[0] == heard) { "the heard game is big in the L" }
    }
}

/** What a tile says under its name while nothing is old enough yet (design pass: "Score in N s"). */
object TileWords {
    fun scoreIn(holding: String?): String? {
        holding ?: return null
        val n = Regex("Showing in (\\d+) s").find(holding)?.groupValues?.get(1) ?: return holding
        return "Score in $n s"
    }
}

/** The remote in multiview (spec.md 1.36 and design section 3's table). Pure: the screen does what it says. */
object MultiviewKeys {
    enum class Action { SWAP, HEAR_LEFT, HEAR_RIGHT, ZAP_UP, ZAP_DOWN, TO_PANEL, OVERLAY, NEXT_CH, PREV_CH, GUIDE_REFUSED, NONE }

    enum class IdleAnswer { KEEP, CLOSE_OTHER, PASS }

    /**
     * QA S1: with "Still watching both?" up, OK keeps both and Back closes the other game, whatever has focus; any other
     * key keeps both too and still does its job (Play/Pause is never swallowed). Not asking: every key passes.
     */
    fun idleAnswer(k: Int, asking: Boolean): IdleAnswer = when {
        !asking -> IdleAnswer.PASS
        k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER || k == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> IdleAnswer.KEEP
        k == android.view.KeyEvent.KEYCODE_BACK -> IdleAnswer.CLOSE_OTHER
        else -> IdleAnswer.PASS
    }

    /** [k] is an Android keycode; [companionOpen]: the L is up (the panel owns the D-pad and OK). */
    fun action(k: Int, companionOpen: Boolean, zapReversed: Boolean = false): Action {
        val up = if (zapReversed) Action.ZAP_DOWN else Action.ZAP_UP
        val down = if (zapReversed) Action.ZAP_UP else Action.ZAP_DOWN
        return when (k) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> Action.SWAP
            android.view.KeyEvent.KEYCODE_CHANNEL_UP -> up
            android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> down
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Action.NEXT_CH
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> Action.PREV_CH
            android.view.KeyEvent.KEYCODE_GUIDE -> Action.GUIDE_REFUSED
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> if (companionOpen) Action.TO_PANEL else Action.HEAR_LEFT
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (companionOpen) Action.TO_PANEL else Action.HEAR_RIGHT
            android.view.KeyEvent.KEYCODE_DPAD_UP -> if (companionOpen) Action.TO_PANEL else up
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (companionOpen) Action.TO_PANEL else down
            android.view.KeyEvent.KEYCODE_INFO -> Action.OVERLAY
            else -> Action.NONE
        }
    }
}

/**
 * Second opinion 13: two games left on for hours hold both household logins. After [IDLE_MS] with no key press the
 * screen asks "Still watching both?"; OK keeps both, Back or [ANSWER_MS] with no answer closes the other game.
 */
class IdleGuard(private val idleMs: Long = IDLE_MS, private val answerMs: Long = ANSWER_MS) {
    enum class State { WATCHING, ASKING, CLOSE_OTHER }

    private var lastKey = 0L
    private var askedAt: Long? = null

    fun start(now: Long) { lastKey = now; askedAt = null }
    fun key(now: Long) { lastKey = now; askedAt = null }

    fun state(now: Long): State {
        val a = askedAt
        if (a != null) return if (now - a >= answerMs) State.CLOSE_OTHER else State.ASKING
        if (now - lastKey >= idleMs) { askedAt = now; return State.ASKING }
        return State.WATCHING
    }

    companion object {
        const val IDLE_MS = 4 * 3600_000L
        const val ANSWER_MS = 60_000L
    }
}

/**
 * Design section 2 "Decoders": what happens when the second decoder can't keep up. Hardware for both: normal. Tile B
 * fell to a software decoder: kept while it drops under 10% of frames over 10 s. It can't start, or drops 10% or more:
 * tile B stops, its login goes back, and they're on one game with [MESSAGE]. The heard game keeps playing whenever it can.
 */
object TileDecoderPolicy {
    const val WINDOW_MS = 10_000L
    const val MAX_DROP = 0.10
    /** Fewer frames than this in a window is too little to judge (a stall, a slow start). */
    const val MIN_FRAMES = 30
    const val MESSAGE = "This TV couldn't play two games at once on that channel."

    enum class Verdict { KEEP, STOP }

    fun isDecoderFailure(code: Int) = code in setOf(
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    )

    /** Android's own software decoders (and FFmpeg); a vendor decoder counts as hardware. */
    fun isSoftware(name: String?) = name != null && (name.startsWith("OMX.google.") || name.startsWith("c2.android.") || name.contains("ffmpeg", ignoreCase = true))

    /** One 10 s window's verdict from the decoder's [dropped] and [rendered] frame counts in it. */
    fun verdict(decoder: String?, dropped: Int, rendered: Int): Verdict {
        if (!isSoftware(decoder)) return Verdict.KEEP
        val total = dropped + rendered
        if (total < MIN_FRAMES) return Verdict.KEEP
        return if (dropped.toDouble() / total >= MAX_DROP) Verdict.STOP else Verdict.KEEP
    }
}
