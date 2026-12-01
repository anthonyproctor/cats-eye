package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.Json

/**
 * 1.17 Looks: three visual designs over the same app. A Look is a thin shell (its nav, Home hero and show page
 * layout); everything else (cards, rows, the expanded card, Top 10, service chips, Sports, the player, search,
 * settings) is shared. See docs/design/looks.md for the split and the rule for new features.
 */
enum class LookId(val label: String, val blurb: String, val defaultAccent: AccentId) {
    CINEMATIC("Cinematic", "Full-screen art, top tabs, wide cards", AccentId.AMBER),
    PILLS("Clean pills", "Pill nav, tinted backdrop, poster rows", AccentId.TEAL),
    RAIL("Library rail", "Left rail, inset hero, episode grid", AccentId.LAVENDER),
}

/** Accent colors offered in Settings > Appearance. Each Look has its own default (from the mockups). */
enum class AccentId(val label: String, val argb: Long, val onArgb: Long) {
    AMBER("Amber", 0xFFF2B24C, 0xFF1A1206),
    TEAL("Teal", 0xFF7FD3E0, 0xFF0B1A1E),
    LAVENDER("Purple", 0xFFB8A4FF, 0xFF16112B),
    ROSE("Rose", 0xFFF2909F, 0xFF2A0E14),
}

/**
 * 1.19: how much fits on a browse screen (Settings > Appearance > Size). Compact is the default (a record from before
 * 1.19 has no size and reads as Compact); Comfortable keeps 1.18's sizes. Same in every Look (spec, 1.19).
 */
enum class UiSize(val label: String) {
    COMPACT("Compact"),
    COMFORTABLE("Comfortable");

    companion object { fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) } ?: COMPACT }
}

/**
 * 1.22: what the hero does when focus goes down into the rows (Cinematic and Library rail). [PINNED] (the default,
 * Prime Video's TV pattern): it stays at the top showing the focused title, and the rows scroll under it. [SLIDES]:
 * 1.19 to 1.21, it slides away and the rows take the screen. A record without it (before 1.22) reads as PINNED.
 */
enum class HeroMode(val label: String) {
    PINNED("Stays at the top"),
    SLIDES("Slides away");

    companion object { fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) } ?: PINNED }
}

/** A profile's Look, its accent per Look (null = that Look's default), its Size and (1.22) its hero. Stored per profile, synced. */
data class LookPrefs(val look: LookId = LookId.CINEMATIC, val accents: Map<LookId, AccentId> = emptyMap(), val size: UiSize = UiSize.COMPACT, val hero: HeroMode = HeroMode.PINNED) {
    val accent: AccentId get() = accents[look] ?: look.defaultAccent
    fun withAccent(a: AccentId) = copy(accents = accents + (look to a))
    fun toJson(): String = Json.obj("look" to look.name, "accents" to accents.entries.associate { (k, v) -> k.name to v.name }, "size" to size.name, "hero" to hero.name)
}

object Looks {
    fun parse(json: String?): LookPrefs? {
        val m = Json.parseObj(json) ?: return null
        val look = LookId.entries.firstOrNull { it.name == Json.s(m, "look") } ?: LookId.CINEMATIC
        val acc = (m["accents"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
            val l = LookId.entries.firstOrNull { it.name == k } ?: return@mapNotNull null
            val a = AccentId.entries.firstOrNull { it.name == v } ?: return@mapNotNull null
            l to a
        }.toMap()
        return LookPrefs(look, acc, UiSize.parse(Json.s(m, "size")), HeroMode.parse(Json.s(m, "hero")))
    }

    /** The layout at start, and whether the profile was on a cut classic layout (then it moves to Cinematic). */
    data class Resolved(val layout: LayoutStyle, val fromClassic: Boolean)

    /**
     * The profile's layout at start (owner, 1.17: Cinematic is the main look; the classic layouts are cut).
     * - Look and Guide are kept.
     * - Someone on a classic layout moves to the Look, Cinematic with its default accent ([Resolved.fromClassic]):
     *   a stored Cinema, Hub or Classic, a Glass chosen in 1.17, or an older install on the old default (Glass) that
     *   picked a non-default classic theme ([classicTheme] Cinema or Amber), which used to keep Glass.
     * - Anything else (nothing stored, an unchosen Glass, an unknown name) is the Look, as for a new install.
     */
    fun resolveLayout(stored: String?, chosenIn117: Boolean, classicTheme: String?): Resolved {
        LayoutStyle.parseOrNull(stored)?.let { return Resolved(it, false) }
        val name = stored?.uppercase()
        val glassDefault = (name == null || name == "GLASS") && !chosenIn117
        val wasClassic = if (glassDefault) classicTheme == "CINEMA" || classicTheme == "AMBER" else name in LayoutStyle.REMOVED
        return Resolved(LayoutStyle.LOOK, wasClassic)
    }

    /**
     * Whether the Look's palette and shell apply. Guide-as-Home takes the Look once one is chosen (or on a new
     * install); an older install on Guide keeps its theme until then.
     */
    fun lookActive(layout: LayoutStyle, lookChosen: Boolean, legacyInstall: Boolean): Boolean = when {
        layout == LayoutStyle.LOOK -> true
        else -> lookChosen || !legacyInstall
    }

    /** Rows that OK plays straight away (resume or the next episode) instead of opening the details page. */
    val PLAY_ON_OK = setOf(AppState.CONTINUE, AppState.NEW_EPISODES, "home:featured", "home:hero")
    /**
     * Living room review #9: a Continue Watching row filtered by a service chip is renamed "svc:<service>:<view>:continue",
     * and OK on it opened the page. The row's own id is the part after the last service prefix.
     */
    fun baseRowId(rowId: String): String = if (rowId.startsWith("svc:")) rowId.split(':').drop(3).joinToString(":").ifEmpty { rowId } else rowId
    fun playsOnOk(rowId: String) = baseRowId(rowId) in PLAY_ON_OK

    /** 1.19: the hero slides away (and comes back) over this long, between the spec's 300 and 500 ms. */
    const val HERO_SLIDE_MS = 400
    /** The hero follows the focused tile once the remote has rested this long (spec, size and look targets). */
    const val FOLLOW_DEBOUNCE_MS = 300L
    /** After this much rest on a title, its muted trailer may start in the hero. */
    const val TRAILER_REST_MS = 1_500L
    /** Spec targets, checked by the screenshot tests: hero height share, widened card, browse overlays. */
    const val HERO_MAX_SHARE = 0.55f
    const val WIDE_CARD_MAX = 2.1f
    const val WIDE_CARD = 2.0f
    const val OVERLAY_MAX_SHARE = 0.35f

    /** Home's hero rotates through at most this many items, slowly, and only when the remote is idle. */
    const val HERO_MAX = 5
    const val HERO_ROTATE_MS = 12_000L
    const val HERO_IDLE_MS = 10_000L

    /**
     * True when the hero should advance: the remote has been idle long enough and the current item has had its time.
     * Never while one of the hero's buttons has focus (garage 1.17: OK acted on a title that had just rotated in).
     */
    fun heroShouldAdvance(nowMs: Long, lastKeyMs: Long, shownSinceMs: Long, items: Int, buttonFocused: Boolean = false): Boolean =
        !buttonFocused && items > 1 && nowMs - lastKeyMs >= HERO_IDLE_MS && nowMs - shownSinceMs >= HERO_ROTATE_MS

    /** The widened Pills card's face: its [art], a TMDB title [logo] over it, and whether our [textTitle] goes on it. */
    data class WideFace(val art: String?, val logo: String?, val textTitle: Boolean)

    /**
     * Garage 1.17: provider key art often has the title lettered in, so our title over it showed twice. Our title (or
     * TMDB's logo) goes only over a text-free TMDB backdrop. Other art carries no overlaid title; the caption under
     * the card names it ([captionBelow]; a card with no caption keeps the overlaid title). No art at all: our title,
     * once.
     */
    fun wideFace(textlessBackdrop: String?, logo: String?, otherArt: String?, captionBelow: Boolean): WideFace = when {
        textlessBackdrop != null -> WideFace(textlessBackdrop, logo, textTitle = logo == null)
        otherArt != null -> WideFace(otherArt, null, textTitle = !captionBelow)
        else -> WideFace(null, null, textTitle = true)
    }

    /** What a show page's primary button does. */
    enum class ShowAction { RESUME, PLAY_NEW, PLAY_FIRST }

    /**
     * The show page's one primary action. Garage 1.17: a partly watched episode wins over a new one (the page said
     * "Play new S1:E3" while S1:E2 was half watched); then the first new episode; then the first episode.
     */
    fun <E : Any> showPrimary(resume: E?, firstNew: E?, first: E?): Pair<ShowAction, E>? = when {
        resume != null -> ShowAction.RESUME to resume
        firstNew != null -> ShowAction.PLAY_NEW to firstNew
        first != null -> ShowAction.PLAY_FIRST to first
        else -> null
    }

    /** "38 min left", "1 h 5 min left"; nothing for a finished or unknown duration. */
    fun timeLeft(positionMs: Long, durationMs: Long): String? {
        if (durationMs <= 0) return null
        val left = ((durationMs - positionMs).coerceAtLeast(0) + 59_999) / 60_000
        if (left <= 0) return null
        return if (left >= 60) "${left / 60} h ${left % 60} min left" else "$left min left"
    }
}
