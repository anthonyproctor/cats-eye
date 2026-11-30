package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * final-1.16.1 M2: the Netflix and IMDb downloads (and TMDB) set no User-Agent, so Android sent its default,
 * which names the TV's model. SECURITY.md: nothing about the TV is sent.
 */
class UserAgentTest {
    private fun src(name: String) = listOf(File("src/main/java/me/proctor/shieldplayer/$name"), File("app/src/main/java/me/proctor/shieldplayer/$name"))
        .first { it.exists() }.readText()

    @Test fun theAgentNamesOnlyTheApp() {
        assertEquals("CatsEye/" + BuildConfig.VERSION_NAME, AppAgent.UA)
        assertTrue(WikiOriginals.USER_AGENT.startsWith(AppAgent.UA + " ("))
        listOf("Dalvik", "Linux", "Android ", "Build/", "SHIELD").forEach { assertTrue(it, it !in AppAgent.UA) }
    }

    @Test fun everyPublicFetcherSetsIt() {
        // Netflix Top 10, IMDb ratings and TMDB artwork open their own connections; everything else goes through BoundedHttp.
        listOf("ServiceSync.kt", "Imdb.kt", "Artwork.kt").forEach { assertTrue(it, src(it).contains("AppAgent.on(c)")) }
        val bounded = src("WhereToWatch.kt").substringAfter("object BoundedHttp")
        assertTrue(bounded.substringBefore("val code = c.responseCode").contains("AppAgent.on(c)"))
    }
}
