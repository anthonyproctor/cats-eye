package me.proctor.shieldplayer

/**
 * 1.45: the list being checked before anything is saved. Immutable, so the TV and the phone page always show one whole
 * version of it; every change makes a new [version] and a phone page sent from an older one is shown again instead of
 * being applied. Pure (BringListTest).
 *
 * 1.46: movies and shows have a list of their own, of at most [cap], whose row numbers start after [base].
 */
data class BringList(val rows: List<Row> = emptyList(), val version: Int = 0, val cut: Boolean = false, val base: Int = 0, val cap: Int = BringNames.MAX_NAMES) {
    enum class Kind { FOUND, PICK, MISSING }

    /**
     * One name. [options]: the one channel found, or up to three to pick from. [pick]: which is chosen (null: none yet).
     * [on]: false when the person left it out. [already]: it's a favorite now, so there's nothing to add.
     */
    data class Row(val id: Int, val typed: String, val options: List<BringHit>, val pick: Int?, val on: Boolean = true, val already: Boolean = false, val more: Int = 0) {
        val hit: BringHit? get() = pick?.let(options::getOrNull)
        val kind: Kind get() = when { pick != null -> Kind.FOUND; options.isNotEmpty() -> Kind.PICK; else -> Kind.MISSING }
        /** Still waiting for an answer (left out counts as an answer). */
        val open: Boolean get() = on && pick == null && options.isNotEmpty()
    }

    private fun next(rows: List<Row>, cut: Boolean = this.cut) = copy(rows = rows, version = version + 1, cut = cut)
    private fun freeId() = (rows.maxOfOrNull { it.id } ?: base) + 1
    private fun row(id: Int, typed: String, m: BringMatch, favorite: (String) -> Boolean): Row {
        val o = m.found?.let(::listOf) ?: m.options
        return Row(id, typed, o, if (m.found != null) 0 else null, already = m.found?.let { favorite(it.id) } == true, more = m.more)
    }

    /** Adds matched names after what's here, dropping any that land on a channel already in the list. */
    fun plus(names: List<Pair<String, BringMatch>>, cut: Boolean = false, favorite: (String) -> Boolean): BringList {
        var id = freeId()
        val have = rows.mapNotNullTo(HashSet()) { it.hit?.id }
        val typed = rows.mapTo(HashSet()) { it.typed.lowercase() }
        val add = names.filter { (t, m) -> if (m.found != null) have.add(m.found.id) else typed.add(t.lowercase()) }.map { (t, m) -> row(id++, t, m, favorite) }
        val room = (cap - rows.size).coerceAtLeast(0)
        return next(rows + add.take(room), this.cut || cut || add.size > room)
    }

    /** Picks option [index] for a row, or none of them (null: skipped). */
    fun pick(id: Int, index: Int?, favorite: (String) -> Boolean): BringList = next(rows.map { r ->
        if (r.id != id || (index != null && index !in r.options.indices)) r
        else r.copy(pick = index, on = index != null, already = index != null && favorite(r.options[index].id))
    })

    /** Leaves a row out, or puts it back in. */
    fun keep(id: Int, on: Boolean): BringList = next(rows.map { if (it.id == id) it.copy(on = on) else it })

    /** A row answered again: with another name typed for it, or a channel picked in search. Its place stays. */
    fun answer(id: Int, typed: String, m: BringMatch, favorite: (String) -> Boolean): BringList = next(rows.map { if (it.id == id) row(id, typed, m, favorite) else it })

    fun has(channelId: String) = rows.any { it.on && it.hit?.id == channelId }

    /** Search on the TV: adds a channel at the end, or takes it out again. */
    fun toggle(h: BringHit, favorite: (String) -> Boolean): BringList =
        if (has(h.id)) next(rows.filterNot { it.hit?.id == h.id }) else copy(rows = rows.filterNot { it.hit?.id == h.id }).plus(listOf(h.name to BringMatch(h)), favorite = favorite)

    /** The channels to add, in the order given, each once. */
    val toAdd: List<String> get() = rows.filter { it.on && !it.already }.mapNotNull { it.hit?.id }.distinct()
    val found: Int get() = rows.count { it.on && it.hit != null }
    val open: List<Row> get() = rows.filter { it.open }
    val missing: List<Row> get() = rows.filter { it.on && it.kind == Kind.MISSING }
}

/** Every word this feature shows on the TV and the phone (BringCopyTest: short, plain, no long dashes). */
object BringCopy {
    const val TITLE = "Bring your favorites"
    const val BODY = "Coming from another TV app? Tell Cats Eye the channels, movies and shows you had there, and it finds them here."
    const val PHONE = "Use my phone"
    const val HERE = "Pick channels on this TV"
    const val HERE_TITLES = "Pick movies and shows on this TV"
    const val SETTINGS_LINE = "Add the channels, movies and shows you had in another TV app, all at once. Type or paste the names on your phone, or pick them here."
    const val PHONE_TITLE = "On your phone"
    val PHONE_STEPS = listOf("1. Scan this with your phone's camera.", "2. Type or paste your channels, movies and shows.", "3. Press Find them.")
    const val PHONE_LINE = "Your phone needs to be on this home's Wi-Fi."
    const val PHONE_OPEN = "Your phone is connected."
    const val PHONE_OPEN_LINE = "Type or paste your lists there. They show up here next."
    const val PHONE_GONE = "The code ran out."
    const val NEW_CODE = "Show a new code"
    const val NO_NET = "This needs Wi-Fi or Ethernet."
    const val LIST_TITLE = "Check your list"
    const val ADD_MORE = "Add channels"
    const val ADD_TITLES = "Add movies and shows"
    const val TITLES = "Movies and shows"
    const val SEARCH = "Search for it"
    const val SKIP_ONE = "Skip this one"
    const val UNDO = "Undo"
    const val UNDONE = "Undone. Your lists are how they were."
    const val LOADING = "Getting your channels ready\u2026"
    const val NO_CHANNELS = "Your channels haven't loaded yet. Try again in a minute, in Settings > Live TV and guide."
    const val SEARCH_HINT = "Type a channel name. Press OK on each one you want."
    const val TITLE_HINT = "Type part of a title. Press OK on each one you want."
    const val DONE_LATER = "Favorites: skipped. Later: Settings > Live TV and guide"
    const val CUT = "That's the most one list can hold: 200 channels. Add the rest after this."
    const val CUT_TITLES = "That's the most one list can hold: 300 movies and shows. Add the rest after this."

    private fun ch(n: Int) = if (n == 1) "1 channel" else "$n channels"

    /** "28 found. 1 to pick. 1 not found." */
    fun summary(vararg l: BringList): String = listOfNotNull(
        "${l.sumOf { it.found }} found.", l.sumOf { it.open.size }.takeIf { it > 0 }?.let { "$it to pick." }, l.sumOf { it.missing.size }.takeIf { it > 0 }?.let { "$it not found." },
    ).joinToString(" ")
    private fun ti(n: Int) = if (n == 1) "1 title" else "$n titles"
    fun add(n: Int, titles: Int = 0) = if (titles == 0) "Add ${ch(n)}" else if (n == 0) "Add ${ti(titles)}" else "Add all ${n + titles}"
    fun pickNext(n: Int) = if (n == 1) "Answer 1 question" else "Answer $n questions"
    fun which(typed: String) = "Which one is \u201C$typed\u201D?"
    fun noMatch(typed: String) = "\u201C$typed\u201D wasn't found."
    const val NO_MATCH_LINE = "It may have another name here. Search for part of it, or skip it."
    fun moreLine(n: Int, title: Boolean = false) = if (title) "$n more like it. Search to see them." else "$n more like it. Search with your city to see them."
    /** 1.46: what was added, channels and titles together. */
    fun addedAll(n: Int, clash: Int, titles: Int) = if (titles == 0) added(n, clash) else if (n == 0) "Added ${ti(titles)} to your lists." else "Added ${ch(n)} and ${ti(titles)}."
    fun addedLine(n: Int, titles: Int): String? = when {
        titles == 0 -> ADDED_LINE.takeIf { n > 0 }
        n == 0 -> "They're in My Movies and My Shows, in the order you gave."
        else -> "Channels are in Favorite Channels, the rest in My Movies and My Shows, in the order you gave."
    }
    fun added(n: Int, clash: Int = 0) = if (n == 0 && clash > 0) "Nothing was added." else if (n == 0) "They were all favorites already." else "Added ${ch(n)} to your favorites."
    /** Two stations this app can only store as one (no guide id, same name but for the bracket). */
    fun clash(names: List<String>): String = (names.take(2).joinToString(" and ") + if (names.size > 2) " and ${names.size - 2} more" else "") +
        " can't be kept beside a favorite with nearly the same name. Remove that one first."
    const val ADDED_LINE = "They're in Favorite Channels, in the order you gave."
    fun picked(n: Int) = if (n == 0) "None picked yet" else "$n picked"
    const val OPEN_ROW = "Press OK to pick"
    const val MISSING_ROW = "Not found"
    const val LEFT_OUT = "Left out"
    const val ALREADY = "Already a favorite"
    const val ALREADY_TITLE = "Already in your list"
}
