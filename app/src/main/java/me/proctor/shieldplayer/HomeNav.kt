package me.proctor.shieldplayer

/**
 * Where Home can take you in each layout, and what Back and Menu do on a browse screen. Pure, so a test can prove
 * no layout traps the viewer (recheck-1.8.1 N-H4: Guide-as-Home had no way to Settings, Search or the other tabs).
 */
object HomeNav {
    /** What the nav calls each tab. The first one is "Home" in every layout (owner, 1.13.1; it used to read "Cats Eye"). */
    fun tabLabel(tab: Tab): String = tab.label

    enum class Dest { HOME, LIVE, MOVIES, SHOWS, SPORTS, GUIDE, GUIDE_FILTER, GUIDE_SHIFT, SEARCH, SETTINGS, LAYOUT, EXIT }
    enum class Back { FOCUS_MENU, GO_HOME, OPEN_MENU, CONFIRM_EXIT }
    enum class MenuKey { VIEW_PANEL, HOME_MENU }

    /** What Home offers directly in [layout] (the Look's nav, or the Guide's menu). */
    fun homeMenu(layout: LayoutStyle): List<Dest> = when (layout) {
        LayoutStyle.LOOK -> listOf(Dest.HOME, Dest.LIVE, Dest.MOVIES, Dest.SHOWS, Dest.SPORTS, Dest.GUIDE, Dest.SEARCH, Dest.SETTINGS, Dest.LAYOUT)
        // The grid has no tab bar, so Back (or Menu) opens this menu over it.
        LayoutStyle.GUIDE -> listOf(Dest.HOME, Dest.GUIDE_FILTER, Dest.GUIDE_SHIFT, Dest.LIVE, Dest.MOVIES, Dest.SHOWS, Dest.SPORTS, Dest.SEARCH, Dest.SETTINGS, Dest.LAYOUT, Dest.EXIT)
    }

    /**
     * Back on a browse screen. [menuFocused]: focus is in the tab bar or side menu, or the Guide's menu is open.
     * For Guide-as-Home this is asked only once the grid is back at "now" (the grid handles the first Back itself).
     */
    fun back(layout: LayoutStyle, tab: Tab, menuFocused: Boolean): Back = when {
        // Guide as Home: the first Back at "now" opens the menu, Back on the menu asks to leave.
        tab == Tab.HOME && layout == LayoutStyle.GUIDE -> if (menuFocused) Back.CONFIRM_EXIT else Back.OPEN_MENU
        !menuFocused -> Back.FOCUS_MENU
        tab != Tab.HOME -> Back.GO_HOME
        else -> Back.CONFIRM_EXIT
    }

    /** The Menu key on a browse screen. */
    fun menuKey(layout: LayoutStyle, tab: Tab): MenuKey = when {
        tab == Tab.HOME && layout == LayoutStyle.GUIDE -> MenuKey.HOME_MENU
        else -> MenuKey.VIEW_PANEL
    }
}
