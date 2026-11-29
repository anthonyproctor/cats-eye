package me.proctor.shieldplayer.subs

import me.proctor.shieldplayer.KeyValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MapKV : KeyValue {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String) { map[key] = value }
}

class SrtTest {
    @Test fun basic() {
        val c = Srt.parse("1\n00:00:01,000 --> 00:00:02,500\nHello\n\n2\n00:00:03,000 --> 00:00:04,000\nTwo\nlines\n")
        assertEquals(listOf(SrtCue(1000, 2500, "Hello"), SrtCue(3000, 4000, "Two\nlines")), c)
    }

    @Test fun bomCrlfDotsShortMillisAndNoNumbers() {
        val raw = "﻿00:00:01.5 --> 00:00:02.25\r\nA\r\n\r\n00:01:00,007 --> 00:01:01,000 X1:100 X2:200\r\nB\r\n"
        assertEquals(listOf(SrtCue(1500, 2250, "A"), SrtCue(60007, 61000, "B")), Srt.parse(raw))
    }

    @Test fun oldMacLineEndsAndHoursOverTen() {
        assertEquals(listOf(SrtCue(36_000_000L + 1000, 36_000_000L + 2000, "late")), Srt.parse("1\r10:00:01,000 --> 10:00:02,000\rlate\r"))
    }

    @Test fun skipsJunkEmptyAndBackwardsCues() {
        val raw = "garbage line\n\n1\n00:00:05,000 --> 00:00:04,000\nbackwards\n\n2\n00:00:06,000 --> 00:00:07,000\n\n3\n00:00:08,000 --> 00:00:09,000\n<i>kept</i>\n"
        assertEquals(listOf(SrtCue(8000, 9000, "<i>kept</i>")), Srt.parse(raw))
    }

    @Test fun blankLineInsideCueAndUnsortedInput() {
        val raw = "2\n00:00:10,000 --> 00:00:11,000\nfirst\n\nsecond\n\n1\n00:00:01,000 --> 00:00:02,000\nearly\n"
        val c = Srt.parse(raw)
        assertEquals("early", c[0].text)
        assertEquals("first\nsecond", c[1].text)
    }

    @Test fun numericTextLineIsKept() {
        val c = Srt.parse("1\n00:00:01,000 --> 00:00:02,000\nThe year was\n1984\n\n2\n00:00:03,000 --> 00:00:04,000\nNext\n")
        assertEquals("The year was\n1984", c[0].text)
    }

    @Test fun emptyAndNonsense() {
        assertTrue(Srt.parse("").isEmpty())
        assertTrue(Srt.parse("WEBVTT\n\nnot srt").isEmpty())
    }

    @Test fun shiftAndWriteRoundTrip() {
        val c = listOf(SrtCue(500, 1500, "a"), SrtCue(3_600_000, 3_601_000, "b"))
        assertEquals(listOf(SrtCue(1000, 2000, "a"), SrtCue(3_600_500, 3_601_500, "b")), Srt.shift(c, 500))
        // Earlier: the first cue is clipped at zero, a cue that ends before zero is dropped.
        assertEquals(listOf(SrtCue(0, 500, "a"), SrtCue(3_599_000, 3_600_000, "b")), Srt.shift(c, -1000))
        assertEquals(listOf(SrtCue(3_598_500, 3_599_500, "b")), Srt.shift(c, -1500))
        val text = Srt.write(Srt.shift(c, 500))
        assertTrue(text.startsWith("1\n00:00:01,000 --> 00:00:02,000\na\n\n2\n01:00:00,500 --> 01:00:01,500\nb"))
        assertEquals(Srt.shift(c, 500), Srt.parse(text))
    }
}

class OpenSubtitlesTest {
    private fun r(id: Long, dl: Int, trusted: Boolean = false, hash: Boolean = false, machine: Boolean = false, forced: Boolean = false) =
        SubResult(id, "en", "r$id", dl, trusted, hash, machine, forced, false)

    @Test fun rankingHashThenTrustedThenDownloads() {
        val list = listOf(r(1, 900), r(2, 50, trusted = true), r(3, 10, hash = true), r(4, 5000, machine = true), r(5, 400, trusted = true), r(6, 9000, forced = true))
        assertEquals(listOf(3L, 5L, 2L, 1L, 6L, 4L), OpenSubtitles.rank(list).map { it.fileId })
        // When forced subtitles are wanted, "foreign parts only" files come first.
        assertEquals(6L, OpenSubtitles.rank(list, wantForced = true).first().fileId)
        // Ties break on file id so the order is stable.
        assertEquals(listOf(7L, 8L), OpenSubtitles.rank(listOf(r(8, 10), r(7, 10))).map { it.fileId })
    }

    @Test fun searchParamsSortedAndPreferIds() {
        val movie = OpenSubtitles.searchParams(SubQuery("EN", tmdbId = "10331", imdbId = "tt0063350", title = "X", year = 1968))
        assertEquals(listOf("languages" to "en", "tmdb_id" to "10331", "type" to "movie"), movie)
        assertEquals(listOf("imdb_id" to "63350", "languages" to "en", "type" to "movie"), OpenSubtitles.searchParams(SubQuery("en", imdbId = "tt0063350")))
        assertEquals(listOf("languages" to "en", "query" to "paper harbor", "type" to "movie", "year" to "2026"),
            OpenSubtitles.searchParams(SubQuery("en", tmdbId = "0", title = "Paper Harbor", year = 2026)))
        val ep = OpenSubtitles.searchParams(SubQuery("en", tmdbId = "1399", season = 2, episode = 5, movieHash = "ABCDEF0123456789"))
        assertEquals(listOf("episode_number" to "5", "languages" to "en", "moviehash" to "abcdef0123456789", "parent_tmdb_id" to "1399", "season_number" to "2", "type" to "episode"), ep)
        assertEquals("https://api.opensubtitles.com/api/v1/subtitles?languages=en&query=a+b&type=movie", OpenSubtitles.searchUrl(SubQuery("en", title = "A B")))
    }

    @Test fun parseSearchAndMislabelledFilter() {
        val json = """{"total_count":3,"data":[
          {"attributes":{"language":"en","download_count":282,"from_trusted":false,"moviehash_match":true,"ai_translated":false,"machine_translated":false,
            "foreign_parts_only":false,"hearing_impaired":true,"release":"Made Up Release","feature_details":{"tmdb_id":10331},"files":[{"file_id":111,"file_name":"a.srt"}]}},
          {"attributes":{"language":"en","download_count":"45","release":"","feature_details":{"tmdb_id":999},"files":[{"file_id":222,"file_name":"other.srt"}]}},
          {"attributes":{"language":"en","download_count":7,"files":[]}}]}"""
        val all = OpenSubtitles.parseSearch(json)
        assertEquals(listOf(111L, 222L), all.map { it.fileId })
        assertTrue(all[0].hashMatch && all[0].hearingImpaired)
        assertEquals("other.srt", all[1].release)
        assertEquals(45, all[1].downloads)
        assertEquals(listOf(111L), OpenSubtitles.parseSearch(json, expectTmdb = "10331").map { it.fileId })
        assertTrue(OpenSubtitles.parseSearch("not json").isEmpty())
    }

    @Test fun downloadAndLoginParsing() {
        val d = OpenSubtitles.parseDownload("""{"link":"https://dl.example.invalid/x.srt","remaining":97,"reset_time_utc":"2026-11-30T00:00:00.000Z"}""")
        assertEquals(97, d.remaining)
        assertEquals("https://dl.example.invalid/x.srt", d.link)
        val l = OpenSubtitles.parseLogin("""{"token":"t","base_url":"vip-api.opensubtitles.com","user":{"allowed_downloads":1000}}""")
        assertEquals("https://vip-api.opensubtitles.com/api/v1", l.baseUrl)
        assertEquals(1000, l.allowedDownloads)
        assertNull(OpenSubtitles.parseLogin("""{"status":401}""").token)
    }

    @Test fun ids() {
        assertEquals("63350", OpenSubtitles.imdbDigits("tt0063350"))
        assertNull(OpenSubtitles.imdbDigits("ttabc"))
        assertNull(OpenSubtitles.tmdbDigits("0"))
        assertEquals("10331", OpenSubtitles.tmdbDigits(" 10331 "))
    }

    @Test fun fileHashMatchesReference() {
        // Reference value computed independently in Python (struct '<Q' sums) for the same bytes.
        val data = ByteArray(200_000) { ((it * 7 + 3) % 251).toByte() }
        val head = data.copyOfRange(0, OsHash.CHUNK)
        val tail = data.copyOfRange(data.size - OsHash.CHUNK, data.size)
        assertEquals("e6ed0e283146465f", OsHash.compute(data.size.toLong(), head, tail))
    }
}

class SubtitleStoreTest {
    @Test fun quotaCountsPerUtcDay() {
        val kv = MapKV()
        var now = 1_764_000_000_000L // a fixed instant
        val q = DownloadQuota(kv, { now }, limit = 3)
        assertEquals(3, q.remaining)
        q.record(); q.record()
        assertEquals(2, q.used); assertEquals(1, q.remaining)
        q.record()
        assertFalse(q.canDownload())
        now += 86_400_000L                       // next UTC day: fresh
        assertTrue(q.canDownload()); assertEquals(0, q.used)
        q.record(serverRemaining = 41)           // the server's number wins
        assertEquals(41, q.remaining)
        q.markExhausted()
        assertFalse(q.canDownload())
        assertEquals("Today's 3 subtitle downloads are used up. More after 5:00 PM.", q.exhaustedMessage("5:00 PM"))
    }

    @Test fun perShowMemory() {
        val kv = MapKV()
        val s = SubtitleMemoryStore(kv)
        val show = SubtitleMemoryStore.titleKey('s', "45")
        assertNull(s.get(show))
        s.put(show, SubMemory(true, "es", 123L, -1500))
        assertEquals(SubMemory(true, "es", 123L, -1500), SubtitleMemoryStore(kv).get(show))
        s.update(show, SubMemory(false, null, null, 0)) { it.copy(offsetMs = it.offsetMs + 500) }
        assertEquals(-1000, s.get(show)!!.offsetMs)
        s.update(SubtitleMemoryStore.titleKey('m', "7"), SubMemory(false, null, null, 0)) { it.copy(offsetMs = 500) }
        assertEquals(SubMemory(false, null, null, 500), s.get("m:7"))
        assertNull(s.get("m:8"))
    }

    @Test fun cacheKeys() {
        assertEquals("m_501_en_9001.srt", SubtitleMemoryStore.cacheName('m', "501", "en", 9001))
        assertEquals("e_a_b_c_pt-BR_1.srt", SubtitleMemoryStore.cacheName('e', "a/b c", "pt-BR", 1))
        // Different file, language or title never share a cache file.
        val names = setOf(SubtitleMemoryStore.cacheName('m', "1", "en", 1), SubtitleMemoryStore.cacheName('m', "1", "en", 2),
            SubtitleMemoryStore.cacheName('m', "1", "es", 1), SubtitleMemoryStore.cacheName('e', "1", "en", 1))
        assertEquals(4, names.size)
    }

    @Test fun smartDefaults() {
        assertEquals(SmartDefaults.Decision(true, "en"), SmartDefaults.decide(SubMode.FOREIGN, "spa", "en", null))
        assertEquals(SmartDefaults.Decision(false, "en"), SmartDefaults.decide(SubMode.FOREIGN, "eng", "en", null))
        assertEquals(SmartDefaults.Decision(false, "en"), SmartDefaults.decide(SubMode.FOREIGN, null, "en", null))
        assertEquals(SmartDefaults.Decision(true, "en"), SmartDefaults.decide(SubMode.ON, "en", "en", null))
        assertEquals(SmartDefaults.Decision(false, "en"), SmartDefaults.decide(SubMode.OFF, "fr", "en", null))
        // The show's remembered choice wins over the household default.
        assertEquals(SmartDefaults.Decision(true, "es"), SmartDefaults.decide(SubMode.OFF, "en", "en", SubMemory(true, "es", null, 0)))
        assertEquals(SmartDefaults.Decision(false, "en"), SmartDefaults.decide(SubMode.ON, "fr", "en", SubMemory(false, null, null, 0)))
    }
}
