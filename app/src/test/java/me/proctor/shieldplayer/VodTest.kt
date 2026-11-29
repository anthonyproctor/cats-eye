package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodTest {
    private val creds = Credentials("http://example.invalid:8080", "fake user", "p@ss")

    @Test fun movies() {
        val json = """[
          {"num":1,"name":"Fake Movie (1991)","stream_id":501,"stream_icon":"https://img.invalid/p.jpg","rating":"5.3","category_id":"7","added":"1616770621","container_extension":"mkv"},
          {"name":"No Id"},
          {"name":"Second","stream_id":"502","stream_icon":"","rating":0,"category_id":"7"},
          {"name":"Dup","stream_id":501}
        ]"""
        val m = Vod.parseMovies(json)
        assertEquals(2, m.size)
        assertEquals("Fake Movie", m[0].title)
        assertEquals(1991, m[0].year)
        assertEquals(5.3, m[0].rating!!, 0.001)
        assertEquals("mkv", m[0].ext)
        assertNull(m[1].poster)
        assertNull(m[1].rating)
        assertEquals("mp4", m[1].ext)
        assertTrue(Vod.parseMovies("{}").isEmpty())
    }

    @Test fun titlesAndYears() {
        assertEquals("Paper Harbor (FR)", Vod.cleanTitle("Paper Harbor (2026) (FR)"))
        assertEquals(2026, Vod.yearOf("Paper Harbor (2026) (FR)"))
        assertEquals("Blade Runner 2049", Vod.cleanTitle("Blade Runner 2049 (2017)"))
        assertEquals(2017, Vod.yearOf("Blade Runner 2049 (2017)"))
        assertEquals("1917", Vod.cleanTitle("1917"))
        assertNull(Vod.yearOf("No Year"))
    }

    @Test fun categoryTitleCase() {
        assertEquals("New Releases", "NEW RELEASES".titleCase())
        assertEquals("NFL", "NFL".titleCase())
        assertEquals("ESPN+", "ESPN+".titleCase())
        assertEquals("TV Shows - Current", "TV SHOWS - CURRENT".titleCase())
        assertEquals("24/7", "24/7".titleCase())
        assertEquals("Science Fiction", "Science Fiction".titleCase())
        assertEquals("UFC Fight Night", "UFC FIGHT NIGHT".titleCase())
    }

    @Test fun shows() {
        val json = """[{"series_id":9,"name":"Fake Show","cover":"https://img.invalid/c.jpg",
            "backdrop_path":["https://img.invalid/b.jpg"],"plot":"A plot","genre":"Drama","rating":"7","category_id":"3","last_modified":"100"}]"""
        val s = Vod.parseShows(json)[0]
        assertEquals("https://img.invalid/b.jpg", s.backdrop)
        assertEquals("A plot", s.plot)
        assertEquals(7.0, s.rating!!, 0.001)
    }

    @Test fun seriesInfo() {
        val json = """{"seasons":[],"info":{"plot":"P","backdrop_path":["https://img.invalid/b.jpg"]},
          "episodes":{"2":[{"id":"22","episode_num":2,"title":"Two","container_extension":"mkv","info":{"duration_secs":2700,"plot":"x"}},
                           {"id":"21","episode_num":1,"title":"One","info":{}}],
                      "1":[{"id":"11","episode_num":1,"title":"Pilot","info":{"movie_image":"https://img.invalid/e.jpg"}}]}}"""
        val i = Vod.parseSeriesInfo(json)
        assertEquals(listOf(1, 2), i.seasons)
        assertEquals(listOf("One", "Two"), i.episodes[2]!!.map { it.title })
        assertEquals(2700, i.episodes[2]!![1].durationSec)
        assertEquals("https://img.invalid/e.jpg", i.episodes[1]!![0].image)
        assertEquals("P", i.plot)
        assertTrue(Vod.parseSeriesInfo("garbage").seasons.isEmpty())
    }

    @Test fun movieInfo() {
        val i = Vod.parseMovieInfo("""{"info":{"plot":"Plot","backdrop_path":["https://img.invalid/b.jpg"],"duration_secs":"5400","genre":"Comedy"},"movie_data":{}}""")
        assertEquals("Plot", i.plot)
        assertEquals(5400, i.durationSec)
        assertNull(Vod.parseMovieInfo("[]").plot)
    }

    @Test fun urls() {
        assertEquals("http://example.invalid:8080/movie/fake%20user/p%40ss/501.mkv", Vod.movieUrl(creds, "501", "mkv"))
        assertEquals("http://example.invalid:8080/series/fake%20user/p%40ss/22.mp4", Vod.episodeUrl(creds, "22", "mp4"))
        assertEquals("http://example.invalid:8080/xmltv.php?username=fake+user&password=p%40ss", Xtream.xmltvUrl(creds))
    }

    @Test fun leaguesAndSports() {
        assertEquals("NFL", Catalog.leagueOf("NFL"))
        assertEquals("UFC", Catalog.leagueOf("UFC EVENTS"))
        assertEquals("ESPN+", Catalog.leagueOf("ESPN+"))
        assertEquals("NBA", Catalog.leagueOf("NBA"))
        assertNull(Catalog.leagueOf("WNBA"))          // not NBA
        assertNull(Catalog.leagueOf("SPORTSNET+"))
        assertNull(Catalog.leagueOf("ENGLISH"))
        assertTrue(Catalog.isSports("SOCCER"))
        assertTrue(Catalog.isSports("WNBA"))
        assertFalse(Catalog.isSports("KIDS"))
    }

    @Test fun adultFilter() {
        assertTrue(Catalog.isAdult("FOR ADULTS"))
        assertTrue(Catalog.isAdult("XXX Movies"))
        assertTrue(Catalog.isAdult("Adult 18+"))
        assertFalse(Catalog.isAdult("KIDS"))
        assertTrue(Catalog.isAdult("ADULTS ONLY"))
        assertFalse(Catalog.isAdult("ADULT SWIM"))
        assertFalse(Catalog.isAdult("Young Adult Fiction"))
        assertFalse(Catalog.isAdult("ADULTERY DRAMA"))
    }

    @Test fun accountInfo() {
        assertEquals(1, Xtream.checkAuth("""{"user_info":{"auth":1,"status":"Active","max_connections":"1"}}""").maxConnections)
        assertEquals(2, Xtream.checkAuth("""{"user_info":{"auth":1,"max_connections":2}}""").maxConnections)
        assertEquals(1, Xtream.checkAuth("""{"user_info":{"auth":1}}""").maxConnections)
    }

    @Test fun epgIdParsed() {
        val c = Xtream.parseStreams("""[{"stream_id":1,"name":"A","category_id":"1","epg_channel_id":" espn.us "},{"stream_id":2,"name":"B","category_id":"1","epg_channel_id":""}]""")
        assertEquals("espn.us", c[0].epgId)
        assertNull(c[1].epgId)
    }
}
