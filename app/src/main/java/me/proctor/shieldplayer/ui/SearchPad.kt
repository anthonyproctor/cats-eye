package me.proctor.shieldplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Living room review #14 (1.17): Search's compact pad, Netflix and Prime Video TV style. Letters, digits, space,
 * backspace and clear in a 6-column grid on the left; results stay visible beside it. No URL keys.
 * Layout and key logic are pure so they can be tested.
 */
object SearchPad {
    const val COLS = 6
    const val SPACE = "Space"
    const val BACK = "⌫"
    const val CLEAR = "Clear"
    /**
     * 1.18 (final-1.17 L5): keys are Compose's minimum interactive size (48 dp), so each key's focus box and its label
     * are one box (a 40 dp key got a 48 dp focus node around it, and a11y_check read it as unlabelled).
     */
    val KEY = MIN_TARGET_DP.dp
    val GAP = 2.dp
    /** The pad's width: 6 keys and 5 gaps (298 dp) plus its padding. Spec target: at most 300 dp. */
    val WIDTH = 300.dp
    val END_PAD = 2.dp

    /** Rows of keys. The last row's three keys are two columns wide each. */
    val ROWS: List<List<String>> = listOf("abcdef", "ghijkl", "mnopqr", "stuvwx", "yz1234", "567890").map { r -> r.map { it.toString() } } +
        listOf(listOf(SPACE, BACK, CLEAR))

    fun apply(query: String, key: String): String = when (key) {
        SPACE -> if (query.isEmpty() || query.endsWith(" ")) query else "$query "
        BACK -> query.dropLast(1)
        CLEAR -> ""
        else -> if (query.length >= 60) query else query + key
    }

    /** A character typed on a hardware keyboard or the remote's digits, if the pad takes it. */
    fun typed(c: Char): String? = when {
        c in 'a'..'z' || c in '0'..'9' -> c.toString()
        c in 'A'..'Z' -> c.lowercaseChar().toString()
        c == ' ' -> SPACE
        else -> null
    }

    private fun pos(ch: Char): Pair<Int, Int>? {
        for ((r, row) in ROWS.withIndex()) { val c = row.indexOf(ch.toString()); if (c >= 0) return r to c }
        return null
    }

    /** D-pad presses plus OK presses to type [word] starting on "a" (the spec's press target). */
    fun presses(word: String): Int {
        var at = 0 to 0
        var n = 0
        for (ch in word.lowercase()) {
            val p = pos(ch) ?: continue
            n += kotlin.math.abs(p.first - at.first) + kotlin.math.abs(p.second - at.second) + 1
            at = p
        }
        return n
    }
}

/** The pad itself. [first] is the "a" key's requester (where Search opens). */
@Composable
fun SearchPadPanel(
    query: String,
    onQuery: (String) -> Unit,
    first: FocusRequester,
    voice: (() -> Unit)?,
    showHidden: Boolean,
    /** Null leaves the key out (1.45, Bring your favorites: hidden channels never show there). */
    onShowHidden: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onFocus: (Boolean) -> Unit = {},
) {
    val t = theme
    Column(modifier.width(SearchPad.WIDTH).padding(end = SearchPad.END_PAD).onFocusChanged { onFocus(it.hasFocus) }.probe("searchpad")) {
        // The query, large, with a caret; muted "Search" when empty.
        Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            if (query.isEmpty()) TvText("Search", color = t.textMuted, size = 24.sp, maxLines = 1)
            else TvText(query + "▏", color = t.text, size = 24.sp, maxLines = 1, weight = t.titleWeight)
        }
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(SearchPad.GAP)) {
            for ((r, row) in SearchPad.ROWS.withIndex()) {
                Row(horizontalArrangement = Arrangement.spacedBy(SearchPad.GAP)) {
                    for ((c, k) in row.withIndex()) {
                        val wide = row.size < SearchPad.COLS
                        val w = if (wide) SearchPad.KEY * 2 + SearchPad.GAP else SearchPad.KEY
                        val m = Modifier.size(w, SearchPad.KEY).let { if (r == 0 && c == 0) it.focusRequester(first) else it }
                        KeyCell(k, m, small = wide) { onQuery(SearchPad.apply(query, k)) }
                    }
                }
            }
            // Voice and "Show hidden" share the last row, so Right from the pad always lands in the results.
            Row(horizontalArrangement = Arrangement.spacedBy(SearchPad.GAP)) {
                val half = SearchPad.KEY * 3 + SearchPad.GAP * 2
                if (voice != null) KeyCell("\uD83C\uDF99 Voice", Modifier.size(half, SearchPad.KEY), small = true, onClick = voice)
                if (onShowHidden != null) KeyCell(if (showHidden) "\u2713 Hidden" else "Show hidden", Modifier.size(if (voice != null) half else half * 2 + SearchPad.GAP, SearchPad.KEY),
                    small = true, selected = showHidden, onClick = onShowHidden)
            }
        }
    }
}
