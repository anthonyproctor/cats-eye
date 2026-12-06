package me.proctor.shieldplayer.game

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.22.3: ESPN repeats a play ("END QUARTER 2"); two equal LazyColumn keys crashed the app in the living room. */
class CompanionUniqueKeysTest {
    @Test fun repeatsGetSuffixes() {
        val keys = listOf("pl2|0:00|END QUARTER 2", "pl2|0:00|END QUARTER 2", "pl3|13:43|pass incomplete", "pl3|13:43|pass incomplete", "pl2|0:00|END QUARTER 2")
        val u = CompanionFocus.uniqueKeys(keys)
        assertEquals(keys.size, u.toSet().size)
        assertEquals(listOf("pl2|0:00|END QUARTER 2", "pl2|0:00|END QUARTER 2#2", "pl3|13:43|pass incomplete", "pl3|13:43|pass incomplete#2", "pl2|0:00|END QUARTER 2#3"), u)
    }

    @Test fun uniqueKeysUnchanged() {
        val keys = listOf("a", "b", "c")
        assertEquals(keys, CompanionFocus.uniqueKeys(keys))
    }

    @Test fun suffixThatAlreadyExistsIsSkipped() {
        val u = CompanionFocus.uniqueKeys(listOf("k", "k#2", "k"))
        assertEquals(3, u.toSet().size)
        assertEquals(listOf("k", "k#2", "k#3"), u)
    }
}
