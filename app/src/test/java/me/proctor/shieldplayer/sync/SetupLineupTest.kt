package me.proctor.shieldplayer.sync

import android.content.Context
import me.proctor.shieldplayer.Lineup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.48: Save lineup on the setup page with English only on. It used to send back every foreign category as hidden by name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SetupLineupTest {
    @Test fun savingThePageDoesntMakeEnglishOnlyPermanent() {
        val ctx: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val sync = SyncManager.get(ctx); val me = Profiles(sync.store).add("Me").id; sync.currentProfile = me
        sync.store.put("p/$me/lineup/rules", Lineup.englishOnly(Lineup.NONE.copy(hiddenCategories = setOf("kids"), hiddenLanguages = setOf("de"))).toJson())
        val cats = listOf("US | News", "KIDS", "FR | Cinema", "DE | Krimi")
        val srv = SetupServer(ctx, { cats }) { }
        fun page() = ((Json.parseObj(srv.api("GET", "/api/state", emptyMap<String, Any>()))!!["state"] as Map<*, *>)["lineup"] as Map<*, *>)["categories"] as List<*>
        val shown = page().filterIsInstance<Map<*, *>>()
        assertEquals("ticked: only what's hidden by name", listOf("KIDS"), shown.filter { it["hidden"] == true }.map { it["name"] })
        assertEquals("and the rest says why", listOf("FR | Cinema", "DE | Krimi"), shown.filter { it["foreign"] == true }.map { it["name"] })
        // What the page's Save lineup sends.
        srv.api("POST", "/api/lineup", mapOf("hidden" to shown.filter { it["hidden"] == true }.map { it["name"] }, "only" to "en"))
        fun rules() = Lineup.parse(sync.store.get("p/$me/lineup/rules")!!.value)
        assertEquals("a hidden language isn't lost by saving", setOf("de"), rules().hiddenLanguages)
        val off = rules().copy(keepOnly = null)
        assertFalse("English only off: French is back", off.hidesSection('l', "FR | Cinema"))
        assertTrue(off.hidesSection('l', "KIDS")); assertTrue(off.hidesSection('l', "DE | Krimi"))
        // Show everything (the page's preset) does.
        srv.api("POST", "/api/lineup", mapOf("hidden" to emptyList<String>(), "only" to "", "langs" to emptyList<String>()))
        assertTrue(cats.none { rules().hides(it) })
        // Somebody removed on this very page: their lineup isn't written for nobody.
        Profiles(sync.store).add("Sam"); srv.api("POST", "/api/profiles/remove", mapOf("id" to me))
        assertEquals(false, Json.parseObj(srv.api("POST", "/api/lineup", mapOf("hidden" to listOf("KIDS"), "only" to "")))!!["ok"])
        assertTrue(sync.store.live("p/$me/").isEmpty())
    }
}
