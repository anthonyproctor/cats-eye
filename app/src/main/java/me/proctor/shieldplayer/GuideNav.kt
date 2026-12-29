package me.proctor.shieldplayer

/**
 * gc-fix (owner: "can't even seem to be able to navigate to categories"): Left from the guide grid's first visible
 * column opens the Categories rail; Right or Back on the rail closes it and the grid keeps its cell. Pure; tested in
 * GuideNavTest.
 */
object GuideNav {
    /** 1.49.2: the grid, opened when its times began at [base] (two hours before), is two hours or more behind [nowSlot], with no press for [idleMs]. */
    fun leftBehind(base: Long, nowSlot: Long, idleMs: Long) = nowSlot - base >= 4 * 3600 && idleMs >= 30 * 60_000L

    /**
     * Left opens the rail when the focused cell starts at (or before) the left edge of the view and the view shows
     * now, or there is nothing earlier to page to. Scrolled into the future or the past, Left moves back as before.
     */
    fun leftOpensRail(cellStart: Long, viewStart: Long, nowView: Long, minTime: Long): Boolean =
        cellStart <= viewStart && (viewStart == nowView || cellStart - 1 < minTime)
}
