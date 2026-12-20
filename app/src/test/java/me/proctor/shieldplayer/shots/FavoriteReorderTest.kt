package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.FavoriteOrder.Move
import me.proctor.shieldplayer.GuideFilter
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.40.1 (Anthony 2026-12-20): Hold OK on a favorite in the Favorite Channels row offers Move left, Move right and
 * Move to front; the row, the Live guide's Favorites filter and the guide's "Your channels" all follow the new order.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FavoriteReorderTest {
    @Test fun reorderTheFavoritesRow() {
        val h = ShotHarness()
        h.state.go(Tab.LIVE); h.settle(2_000)
        val picks = h.state.guideChannels().flatMap { it.second }.distinctBy { h.state.feedHeadOf(it.streamId) ?: it.streamId }.take(3)
        assertEquals("the demo has three channels to favorite", 3, picks.size)
        picks.forEach { if (!h.state.isFavorite(it.streamId)) h.state.toggleFavorite(it); Thread.sleep(2) }
        h.settle(500)
        val ids = picks.map { it.streamId }
        assertEquals(ids, h.state.favoriteRowIds())
        fun row() = h.state.rowsCached(Tab.LIVE).firstOrNull { it.id == AppState.FAVORITES }?.tiles?.filterIsInstance<Tile.Live>()?.map { it.channel.streamId }
        h.settle(500)
        assertEquals(ids, row())
        assertEquals(listOf(Move.RIGHT), h.state.favoriteMoves(picks[0]))
        assertEquals(listOf(Move.LEFT, Move.FRONT), h.state.favoriteMoves(picks[2]))
        h.state.moveFavorite(picks[2], Move.FRONT); h.settle(800)
        val front = listOf(ids[2], ids[0], ids[1])
        assertEquals(front, h.state.favoriteRowIds())
        assertEquals("the Live row follows", front, row())
        assertEquals("the guide's Favorites filter follows", front, h.state.guideChannels(GuideFilter.FAVORITES).flatMap { it.second }.map { it.streamId })
        h.state.refreshGuidePicks()
        val yours = h.state.guideChannelsYoursFirst().first().second.map { it.streamId }
        assertTrue("Your channels leads with them in that order", yours.take(3) == front)
        h.state.moveFavorite(picks[2], Move.RIGHT); h.settle(500)
        assertEquals(listOf(ids[0], ids[2], ids[1]), h.state.favoriteRowIds())
        h.state.moveFavorite(picks[1], Move.LEFT); h.settle(500)
        assertEquals(listOf(ids[0], ids[1], ids[2]), h.state.favoriteRowIds())
    }
}
