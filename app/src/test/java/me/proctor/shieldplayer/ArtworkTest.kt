package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkTest {
    private fun v(key: String, type: String = "Trailer", official: Boolean = false, lang: String? = "en", site: String = "YouTube", pub: String = "2020-01-01") =
        Tmdb.Video(key, site, type, official, lang, pub)

    @Test fun tmdbAndEspnAnswersAreCapped() { // release check M8: never buffer a huge answer whole
        var served = 0L
        val endless = object : java.io.InputStream() {
            override fun read() = 'x'.code.also { served++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int { java.util.Arrays.fill(b, off, off + len, 'x'.code.toByte()); served += len; return len }
        }
        assertNull(Tmdb.body(endless))
        assertTrue(served <= Tmdb.MAX_BODY + 32 * 1024)
        assertEquals("{\"id\":1}", Tmdb.body("{\"id\":1}".byteInputStream()))
    }

    @Test fun trailerSelection() {
        // The provider's own trailer wins, as an id or a link.
        assertEquals("abcdefghijk", Trailers.pick("abcdefghijk", listOf(v("zzzzzzzzzzz", official = true))))
        assertEquals("abcdefghijk", Trailers.pick("https://www.youtube.com/watch?v=abcdefghijk&t=3", emptyList()))
        assertEquals("abcdefghijk", Trailers.pick("https://youtu.be/abcdefghijk", emptyList()))
        // Junk from the provider falls through to TMDB.
        assertEquals("officialEN1", Trailers.pick("not a trailer", listOf(v("teaserAAAAA", type = "Teaser", official = true), v("unofficialE"), v("officialEN1", official = true))))
        // Official first, then the viewer's language, then language-free, then newest.
        assertEquals("officialEN1", Trailers.pick(null, listOf(v("officialFR1", official = true, lang = "fr"), v("officialEN1", official = true))))
        assertEquals("newerOffic1", Trailers.pick(null, listOf(v("olderOffic1", official = true, pub = "2019-01-01"), v("newerOffic1", official = true, pub = "2021-01-01"))))
        assertEquals("noLangOffi1", Trailers.pick(null, listOf(v("officialFR1", official = true, lang = "fr"), v("noLangOffi1", official = true, lang = null))))
        // Only YouTube trailers count; nothing usable means no button.
        assertNull(Trailers.pick(null, listOf(v("vimeo123456", site = "Vimeo"), v("featurette1", type = "Featurette"))))
        assertNull(Trailers.pick("", emptyList()))
    }

    @Test fun parsesMovieDetails() {
        val body = """{"id":10331,"title":"X","release_date":"1968-10-04","runtime":96,"overview":"Ghouls.","backdrop_path":"/b.jpg","poster_path":"/p.jpg",
          "genres":[{"name":"Horror"}],
          "images":{"logos":[{"file_path":"/fr.png","iso_639_1":"fr","vote_average":9},{"file_path":"/en.svg","iso_639_1":"en","vote_average":8},{"file_path":"/en.png","iso_639_1":"en","vote_average":5}],
                    "backdrops":[{"file_path":"/text.jpg","iso_639_1":"en"},{"file_path":"/clean.jpg","iso_639_1":null}]},
          "credits":{"cast":[{"name":"Pat Doe","character":"Ben","profile_path":"/f.jpg"}]},
          "videos":{"results":[{"key":"abcdefghijk","site":"YouTube","type":"Trailer","official":true,"iso_639_1":"en"}]},
          "release_dates":{"results":[{"iso_3166_1":"GB","release_dates":[{"certification":"15"}]},{"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"NR"}]}]}}"""
        val d = Tmdb.parse(body, tv = false)!!
        assertEquals("/en.png", d.logo); assertEquals("/clean.jpg", d.backdrop); assertEquals(1968, d.year); assertEquals(96, d.runtimeMin)
        assertEquals("NR", d.rating); assertEquals("Ben", d.cast[0].role); assertEquals("abcdefghijk", Trailers.pick(null, d.videos))
        assertEquals("https://image.tmdb.org/t/p/w780/b.jpg", Tmdb.backdrop("/b.jpg", light = true))
        assertTrue(Tmdb.validKeyShape("0123456789abcdef0123456789abcdef")); assertTrue(!Tmdb.validKeyShape("hello"))
    }

    @Test fun parsesShowSeasonAndEspn() {
        val tv = """{"id":5,"first_air_date":"2022-05-05","episode_run_time":[50],"number_of_seasons":3,"content_ratings":{"results":[{"iso_3166_1":"US","rating":"TV-14"}]},
          "aggregate_credits":{"cast":[{"name":"Robin Roe","roles":[{"character":"Captain"}]}]}}"""
        val d = Tmdb.parse(tv, tv = true)!!
        assertEquals("TV-14", d.rating); assertEquals(50, d.runtimeMin); assertEquals("Captain", d.cast[0].role); assertEquals(3, d.seasons)
        val s = Tmdb.parseSeason("""{"episodes":[{"season_number":1,"episode_number":2,"still_path":"/s.jpg","name":"Two","runtime":48}]}""")
        assertEquals(Tmdb.Still(1, 2, "/s.jpg", "Two", 48), s[0])
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/hockey/nhl/teams/col", Espn.url("nhl.col"))
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/football/college-football/teams/275", Espn.url("ncaa.wis"))
        val t = Espn.parse("nhl.col", """{"team":{"displayName":"Colorado Avalanche","logos":[{"href":"https://a.espncdn.com/x.png"}],"record":{"items":[{"summary":"14-6-2"}]}}}""")!!
        assertEquals("14-6-2", t.record); assertEquals("https://a.espncdn.com/combiner/i?img=/x.png&w=96&h=96", t.logo) // 1.31 review S4: through ESPN's resizer
    }
}

class GuideIconTest {
    @Test fun xmltvIconsRideWithTheDescription() {
        val xml = """<tv><programme start="20260101120000 +0000" stop="20260101130000 +0000" channel="a"><title>Game</title><icon src="https://img.example/x.jpg"/><desc>Live.</desc></programme>
            <programme start="20260101130000 +0000" stop="20260101140000 +0000" channel="a"><title>News</title><desc>Today.</desc></programme></tv>"""
        val got = ArrayList<String?>()
        me.proctor.shieldplayer.guide.Xmltv.parse(java.io.StringReader(xml), object : me.proctor.shieldplayer.guide.XmltvSink {
            override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) { got += desc }
        })
        val g = me.proctor.shieldplayer.guide.GuideIcons
        assertEquals("https://img.example/x.jpg", g.icon(got[0])); assertEquals("Live.", g.desc(got[0]))
        assertNull(g.icon(got[1])); assertEquals("Today.", g.desc(got[1]))
        assertNull(g.desc(g.pack("https://i/x.jpg", null))); assertEquals("https://i/x.jpg", g.icon(g.pack("https://i/x.jpg", null)))
    }
}

class PosterFallbackTest {
    @Test fun tmdbPosterUrlForPlainPathsOnly() {
        assertEquals("https://image.tmdb.org/t/p/w342/abc_D-1.jpg", Tmdb.poster("/abc_D-1.jpg", light = false))
        assertEquals("https://image.tmdb.org/t/p/w185/abc.jpg", Tmdb.poster("/abc.jpg", light = true))
        assertNull(Tmdb.poster(null, false))
        assertNull(Tmdb.poster("", false))
        assertNull(Tmdb.poster("https://evil.example/x.jpg", false))
        assertNull(Tmdb.poster("/../x.jpg", false))
        assertNull(Tmdb.poster("/x.jpg?y=1", false))
    }
}
