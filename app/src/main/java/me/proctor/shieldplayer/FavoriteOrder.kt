package me.proctor.shieldplayer

/**
 * 1.40.1 (Anthony 2026-12-20): the Home Favorite Channels row can be reordered with the remote. Hold OK on a favorite
 * in that row: Move left, Move right, Move to front. The order is saved per profile (ProfileLibrary.setFavoriteOrder,
 * a synced record) and the Live guide's Favorites filter uses it too.
 */
object FavoriteOrder {
    enum class Move(val label: String) { LEFT("Move left"), RIGHT("Move right"), FRONT("Move to front") }

    /** The moves that change something for [id] in the row as shown ([shown], left to right). */
    fun moves(shown: List<String>, id: String): List<Move> {
        val i = shown.indexOf(id)
        if (i < 0 || shown.size < 2) return emptyList()
        return listOfNotNull(Move.LEFT.takeIf { i > 0 }, Move.RIGHT.takeIf { i < shown.size - 1 }, Move.FRONT.takeIf { i > 1 })
    }

    /**
     * [all] (every favorite, in order) with [id] moved within the row as shown. Favorites not in [shown] (hidden or
     * filtered out) keep their slots, so showing them again puts them back where they were. Null when nothing moves.
     */
    fun apply(all: List<String>, shown: List<String>, id: String, move: Move): List<String>? {
        val row = shown.filter { it in all }
        val i = row.indexOf(id)
        if (i < 0) return null
        val j = when (move) { Move.LEFT -> i - 1; Move.RIGHT -> i + 1; Move.FRONT -> 0 }
        if (j < 0 || j >= row.size || j == i) return null
        val moved = row.toMutableList().apply { add(j, removeAt(i)) }
        return refill(all, row.toSet(), moved)
    }

    private fun refill(all: List<String>, slots: Set<String>, moved: List<String>): List<String> {
        var k = 0
        return all.map { if (it in slots) moved[k++] else it }
    }
}
