package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.looks.HeroMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.31: the home screen said "2 seasons" for Dune: Prophecy while the show page (the provider's episodes) said 1. */
class SeasonCountTest {
    @Test fun providerCountWinsAndSaysWhatsComing() {
        assertEquals("1 season · S2 coming", HeroMeta.seasonsLabel(1, 2))
        assertEquals(listOf("Series", "Sci-Fi", "2024", "1 season · S2 coming"), HeroMeta.show("Sci-Fi", 2024, 1, null, 2))
    }
    @Test fun providerBehindByMoreThanOne() = assertEquals("2 seasons of 5", HeroMeta.seasonsLabel(2, 5))
    @Test fun sameOrProviderAhead() {
        assertEquals("3 seasons", HeroMeta.seasonsLabel(3, 3))
        assertEquals("4 seasons", HeroMeta.seasonsLabel(4, 3))
        assertEquals("1 season", HeroMeta.seasonsLabel(1, null))
    }
    @Test fun unknownProviderFallsBackToTmdb() {
        assertEquals("2 seasons", HeroMeta.seasonsLabel(null, 2))
        assertEquals("2 seasons", HeroMeta.seasonsLabel(0, 2))
        assertNull(HeroMeta.seasonsLabel(null, null))
    }
    @Test fun episodeBeingWatchedStillWins() =
        assertEquals(listOf("Series", "Drama", "2022", "S1:E3"), HeroMeta.show("Drama", 2022, 1, "S1:E3", 2))
}
