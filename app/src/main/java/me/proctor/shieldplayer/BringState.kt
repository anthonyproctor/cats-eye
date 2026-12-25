package me.proctor.shieldplayer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.proctor.shieldplayer.sync.ProfileLibrary
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 1.45 "Bring your favorites" while it's open (spec.md "1.45"). Made by [AppState.openBring] or the set-up guide's step
 * and dropped on the way out, so nothing of it exists otherwise. The TV and the phone page work on the same [list]:
 * changes take the lock, and a phone page sent from an older version of the list is shown again, not applied.
 */
class BringState(
    private val source: () -> BringMatcher,
    private val favorite: (String) -> Boolean,
    /** Saves on the main thread; null when this isn't the profile it was opened for any more. */
    private val saver: (List<String>) -> ProfileLibrary.Added?,
    private val undoer: (List<String>) -> Unit,
    private val onMain: (() -> Unit) -> Unit,
    /** 1.46: movies and shows, the same way: the matcher, what's in My Movies or My Shows, saving (the keys written) and undo. */
    private val titleSource: () -> TitleMatcher = { TitleMatcher(emptyList(), emptyList()) },
    private val inMyList: (String) -> Boolean = { false },
    private val titleSaver: (List<String>) -> List<String>? = { emptyList() },
    private val titleUndoer: (List<String>) -> Unit = {},
) : PhoneSignInServer.ListPages {
    enum class Mode { START, PHONE, LIST, SEARCH, SAVED }

    var mode by mutableStateOf(Mode.START)
    @get:Synchronized var list by mutableStateOf(BringList()); private set
    @get:Synchronized var titles by mutableStateOf(BringList(base = BringTitles.ROW_BASE, cap = BringTitles.MAX_TITLES)); private set
    /** One number for both lists: it changes with either, so a page sent from an older one is shown again. */
    val version: Int get() = list.version + titles.version
    val empty: Boolean get() = list.rows.isEmpty() && titles.rows.isEmpty()
    /** The questions still open, channels first. */
    val open: List<BringList.Row> get() = list.open + titles.open
    /** Search is for movies and shows (else channels). */
    var searchTitles by mutableStateOf(false)
    /** Search answers this row instead of adding to the end. */
    var searchFor by mutableStateOf<BringList.Row?>(null)
    var query by mutableStateOf("")
    /** The phone page: on while a code or a phone is in use; [session] is new for each code. */
    var phoneOn by mutableStateOf(false)
    var session by mutableIntStateOf(0)
    var phoneOpened by mutableStateOf(false)
    /** What the TV shows for the code: the QR's address, the short one, and why there is none. */
    var url by mutableStateOf<String?>(null)
    var shortUrl by mutableStateOf<String?>(null)
    var noNet by mutableStateOf(false)
    /** The open page's session; spent by a save, from either side. */
    @Volatile var link: PhoneLink? = null
    /** The keys the last save added (for Undo), or null before a save. */
    var saved by mutableStateOf<List<String>?>(null); private set
    var savedTitles by mutableStateOf<List<String>?>(null); private set
    /** Names it couldn't keep beside another favorite (said on both screens). */
    var clash by mutableStateOf<List<String>>(emptyList()); private set

    /** Built on first use, never on the main thread; let go with this object. */
    private val matcher by lazy(source)
    private val titleMatcher by lazy(titleSource)
    fun warmUp() { matcher.size }

    fun startPhone() { phoneOpened = false; url = null; shortUrl = null; noNet = false; session++; phoneOn = true; mode = Mode.PHONE }

    /** Reads and matches [text], after what's in the list. Off the main thread. False when it held no names. */
    fun addText(text: String): Boolean {
        val r = BringNames.read(text)
        if (r.names.isEmpty()) return false
        val m = matcher.matchAll(r.names)
        change { it.plus(m, r.cut, favorite) }
        return true
    }

    /** Movies and shows, one a line. Off the main thread. */
    fun addTitles(text: String): Boolean {
        val r = BringTitles.read(text)
        if (r.names.isEmpty()) return false
        val m = r.names.flatMap { titleMatcher.resolve(it) }
        changeTitles { it.plus(m, r.cut, inMyList) }
        return true
    }

    fun isTitle(row: Int) = row > BringTitles.ROW_BASE
    @Synchronized fun change(f: (BringList) -> BringList) { list = f(list) }
    @Synchronized fun changeTitles(f: (BringList) -> BringList) { titles = f(titles) }
    fun pick(row: Int, index: Int?) = if (isTitle(row)) changeTitles { it.pick(row, index, inMyList) } else change { it.pick(row, index, favorite) }
    fun keep(row: Int, on: Boolean) = if (isTitle(row)) changeTitles { it.keep(row, on) } else change { it.keep(row, on) }
    fun toggle(h: BringHit) = if (searchTitles) changeTitles { it.toggle(h, inMyList) } else change { it.toggle(h, favorite) }
    fun answer(row: BringList.Row, h: BringHit) = if (isTitle(row.id)) changeTitles { it.answer(row.id, row.typed, BringMatch(h), inMyList) } else change { it.answer(row.id, row.typed, BringMatch(h), favorite) }
    fun isInMyList(id: String) = inMyList(id)
    /** Opens search for one row, or to pick more channels or titles. */
    fun search(row: BringList.Row? = null, forTitles: Boolean = row != null && isTitle(row.id)) { searchTitles = forTitles; searchFor = row; query = ""; mode = Mode.SEARCH }

    /** Saves the list. Main thread. False when there was nothing it could save. */
    fun save(): Boolean {
        if (mode == Mode.SAVED) return false
        val done = saver(list.toAdd) ?: return false
        link?.consume() // the phone's page is done with, whoever saved
        savedTitles = titleSaver(titles.toAdd) ?: emptyList()
        saved = done.keys; clash = done.clash.map { it.name.trim() }; mode = Mode.SAVED
        return true
    }

    fun undo() { saved?.takeIf { it.isNotEmpty() }?.let(undoer); savedTitles?.takeIf { it.isNotEmpty() }?.let(titleUndoer); saved = null; savedTitles = null; change { l -> l.copy(version = l.version + 1) }; mode = Mode.LIST }

    // ------------------------------------------------------------------ the phone page (server threads)

    override fun page(): String {
        if (!phoneOpened) onMain { phoneOpened = true }
        return if (empty) BringPages.ask() else check()
    }

    private fun check(note: String? = null) = BringPages.check(list, note, titles, version)

    override fun submit(fields: Map<String, String>): String? {
        val names = fields["names"].orEmpty(); val typedTitles = fields["titles"].orEmpty()
        if (fields["act"] == "send") {
            val some = addText(names) or addTitles(typedTitles)
            if (!some) return if (empty) BringPages.ask("Type at least one channel or title.") else null
            onMain { if (mode == Mode.PHONE || mode == Mode.START) mode = Mode.LIST }
            return null
        }
        if (fields["v"]?.toIntOrNull() != version || empty)
            return if (empty) BringPages.ask() else check("Your list changed on the TV. Check it again.")
        val again = fields.entries.mapNotNull { (k, v) -> if (k[0] == 'f' && v.isNotBlank()) k.drop(1).toIntOrNull()?.let { id -> (if (isTitle(id)) BringTitles.read(v) else BringNames.read(v)).names.firstOrNull()?.let { id to it } } else null }
            .take(BringNames.MAX_NAMES + BringTitles.MAX_TITLES).map { (id, name) -> Triple(id, name, if (isTitle(id)) titleMatcher.match(name) else matcher.match(name)) }
        fun answers(l0: BringList, favorite: (String) -> Boolean): BringList {
            var l = l0
            l0.rows.forEach { r ->
                when {
                    !r.on && r.pick == null -> {}
                    r.options.size == 1 && r.pick != null -> l = l.keep(r.id, "k${r.id}" in fields)
                    r.options.isNotEmpty() -> fields["c${r.id}"]?.let { c ->
                        // "-" is None of these; anything that isn't one of the options changes nothing.
                        if (c == "-") l = l.pick(r.id, null, favorite) else c.toIntOrNull()?.takeIf { it in r.options.indices }?.let { l = l.pick(r.id, it, favorite) }
                    }
                }
            }
            again.forEach { (id, name, m) -> if (l0.rows.any { it.id == id && it.kind == BringList.Kind.MISSING }) l = l.answer(id, name, m, favorite) }
            return l
        }
        change { answers(it, favorite) }
        if (titles.rows.isNotEmpty()) changeTitles { answers(it, inMyList) }
        val more = (names.isNotBlank() && addText(names)) or (typedTitles.isNotBlank() && addTitles(typedTitles))
        if (fields["act"] != "save") return null
        // Anything new is looked at before it's added.
        if (more || again.isNotEmpty()) return check("Check the new ones, then add them.")
        if (list.toAdd.isEmpty() && list.found == 0 && titles.toAdd.isEmpty() && titles.found == 0) return check("Nothing is picked yet.")
        val done = CompletableFuture<List<String>?>()
        onMain { done.complete(if (runCatching { save() }.getOrDefault(false)) saved else null) }
        val keys = done.get(20, TimeUnit.SECONDS) ?: return PhoneSignInServer.page("Check the TV", "The TV didn't add them. Your list may already be done there.", false)
        return BringPages.saved(keys.size, clash, savedTitles?.size ?: 0)
    }
}
