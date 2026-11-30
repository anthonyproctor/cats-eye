package me.proctor.shieldplayer

/**
 * gc-fix (owner: "Why is new releases on the menu twice in movies"): no two rows in one list share a name. An
 * app-made row (no provider section) whose name equals a provider category's (case-insensitive, after titleCase)
 * gets " (all sections)" added, since app rows gather titles from every section; the provider's row keeps its own
 * name. Two provider rows with the same name are numbered ("Sports", "Sports 2"). Tested in RowNamesTest.
 */
object RowNames {
    const val APP_SUFFIX = " (all sections)"

    fun distinct(rows: List<BrowseRow>): List<BrowseRow> {
        val provider = rows.filter { it.section != null }.mapTo(HashSet()) { it.title.trim().lowercase() }
        val used = HashSet<String>()
        return rows.map { r ->
            var title = r.title
            if (r.section == null && title.trim().lowercase() in provider) title += APP_SUFFIX
            var n = 2
            val base = title
            while (!used.add(title.trim().lowercase())) title = "$base ${n++}"
            if (title == r.title) r else r.copy(title = title)
        }
    }
}
