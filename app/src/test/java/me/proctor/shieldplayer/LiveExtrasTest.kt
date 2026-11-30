package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 1.12 local features: timeshift buffer, channel edits, reminders, stream info, manifest rules. Demo data only. */
class LiveExtrasTest {
    @Test fun aReminderWaitsForTheProfilePicker() { // release check M1
        assertFalse(me.proctor.shieldplayer.ui.ReminderUi.ready(true, Screen.Profiles))
        assertFalse(me.proctor.shieldplayer.ui.ReminderUi.ready(true, Screen.Loading))
        assertFalse(me.proctor.shieldplayer.ui.ReminderUi.ready(false, Screen.Browse(Tab.HOME)))
        assertTrue(me.proctor.shieldplayer.ui.ReminderUi.ready(true, Screen.Browse(Tab.HOME)))
    }

    @Test fun everyTuneIsANewPlayerRequest() { // release check M4: an open player follows a reminder's switch
        val ch = listOf(Channel("1", "One", "3", null))
        val a = Screen.Player("News", "r", ch, 0, Screen.Browse(Tab.HOME), Screen.Player.nextTune())
        val b = a.copy(tune = Screen.Player.nextTune())
        assertTrue(a != b) // same list and index, still a new request, so PlayerScreen's remember(p.tune) resets
    }

    @Test fun customGroupsCantCarryAdultOrHiddenChannelsPastTheFilter() { // release check M3
        val adult = Channel("1", "Late", "9", null); val news = Channel("2", "News", "3", null); val kids = Channel("4", "Toons", "5", null)
        val live = listOf(
            CategoryGroup(Category(ChannelEdits.CUSTOM_PREFIX + "g1", "Favourites"), listOf(adult, news, kids)),
            CategoryGroup(Category("9", "XXX Adult"), listOf(adult)), CategoryGroup(Category("3", "News"), listOf(news)),
            CategoryGroup(Category("5", "Kids"), listOf(kids)),
        )
        val v = Catalog.visibleLive(live, showAdult = false) { it == "Kids" }
        assertEquals(listOf("Favourites", "News"), v.map { it.category.name })
        assertEquals(listOf("2"), v.first().channels.map { it.streamId })
        assertEquals(3, Catalog.visibleLive(live, showAdult = true) { false }.first().channels.size)
    }


    // ---------------------------------------------------------------- timeshift buffer

    private fun tmp(): File = Files.createTempDirectory("ts").toFile()

    @Test fun timeshiftCapEvictsOldestAndNeverPassesCap() {
        var now = 1_000_000L
        val chunk = 64 * 1024
        val b = TimeshiftBuffer(File(tmp(), "s"), capBytes = 4L * chunk, chunkBytes = chunk, clock = { now })
        val data = ByteArray(10_000) { (it % 251).toByte() }
        repeat(200) { b.append(data, 0, data.size); now += 500; assertTrue("over cap: ${b.bytesOnDisk}", b.bytesOnDisk <= b.capBytes) }
        assertEquals(2_000_000L, b.end)
        assertTrue(b.start > 0)
        assertTrue(b.fileCount <= 5)
        // The evicted part throws; what's kept reads back exactly.
        try { b.read(0, ByteArray(10), 0, 10); fail("evicted byte read") } catch (e: TimeshiftBuffer.Evicted) {}
        val out = ByteArray(1000)
        val pos = b.start + 123
        val n = b.read(pos, out, 0, out.size)
        assertTrue(n > 0)
        for (i in 0 until n) assertEquals(((pos + i) % 10_000 % 251).toByte(), out[i])
        // At the live edge: nothing yet, not an error.
        assertEquals(0, b.read(b.end, out, 0, 10))
        b.close()
        assertEquals(-1, b.read(b.end, out, 0, 10))
    }

    @Test fun timeshiftCloseDeletesFiles() {
        val dir = File(tmp(), "s")
        val b = TimeshiftBuffer(dir, 1L shl 20, chunkBytes = 4096)
        b.append(ByteArray(20_000), 0, 20_000)
        assertTrue(dir.listFiles()!!.isNotEmpty())
        b.close()
        assertFalse(dir.exists())
    }

    @Test fun timeshiftPositionsAreTimedAndPacketAligned() {
        var now = 0L
        val b = TimeshiftBuffer(File(tmp(), "s"), 1L shl 24, chunkBytes = 1 shl 20, clock = { now })
        repeat(30) { b.append(ByteArray(188 * 100), 0, 188 * 100); now += 1_000 }
        val p = b.posAt(10_500)
        assertEquals(0L, p % TimeshiftBuffer.PACKET)
        assertEquals(10_000L, b.timeAt(p))
        assertTrue(b.posAt(-5) >= b.start)
        // A reconnect mid-packet pads back onto a packet boundary.
        b.append(ByteArray(50), 0, 50)
        b.alignToPacket()
        assertEquals(0L, b.end % TimeshiftBuffer.PACKET)
    }

    @Test fun timeshiftAwaitWakesOnWriteAndFailurePassesThrough() {
        val b = TimeshiftBuffer(File(tmp(), "s"), 1L shl 22, chunkBytes = 1 shl 20)
        val t = Thread { Thread.sleep(100); b.append(ByteArray(10), 0, 10) }.apply { start() }
        assertTrue(b.await(0, 5_000))
        t.join()
        assertFalse(b.await(b.end, 50))
        b.fail(java.io.IOException("Response code: 404"))
        try { b.read(b.end, ByteArray(4), 0, 4); fail() } catch (e: java.io.IOException) { assertEquals("Response code: 404", e.message) }
    }

    @Test fun timeshiftCapRespectsFreeSpace() {
        assertEquals(512L shl 20, TimeshiftSession.capFor(512, 100L shl 30))
        assertEquals(1L shl 30, TimeshiftSession.capFor(2048, 4L shl 30))
        assertNull(TimeshiftSession.capFor(512, 200L shl 20)) // a quarter would be under 64 MB: off
    }

    // ---------------------------------------------------------------- channel edits

    private fun ch(id: String, name: String, cat: String = "1") = Channel(id, name, cat, id.toIntOrNull())
    private val live = listOf(
        CategoryGroup(Category("1", "SPORTS"), listOf(ch("1", "One"), ch("2", "Two"), ch("3", "Three"))),
        CategoryGroup(Category("2", "NEWS"), listOf(ch("4", "Four", "2"), ch("5", "Five", "2"))),
    )

    @Test fun editsHideRenameReorderAndGroup() {
        var e = ChannelEdits()
        assertEquals(live, e.apply(live))
        e = e.withHidden("2", true).withName("3", "  Tres\u0007 ").moved("1", listOf("1", "2", "3"), "3", -1).moved("1", listOf("1", "3", "2"), "3", -1)
        e = e.withGroup("Mine", "g1").addToGroup("g1", "5").addToGroup("g1", "1").addToGroup("g1", "2")
        val out = e.apply(live)
        assertEquals(listOf("cg:g1", "1", "2"), out.map { it.category.id })
        assertEquals(listOf("5", "1"), out[0].channels.map { it.streamId }) // hidden 2 left out
        assertEquals(listOf("Tres", "One"), out[1].channels.map { it.name })
        assertEquals("1", out[0].channels[1].categoryId) // keeps its real category
        // Round trip, then reset.
        assertEquals(e, ChannelEdits.parse(e.toJson()))
        assertEquals(live, ChannelEdits.parse(e.toJson()).withHidden("2", false).copy(renamed = emptyMap(), order = emptyMap(), groups = emptyList()).apply(live))
    }

    @Test fun editsCapNamesAndGroups() {
        assertNull(ChannelEdits.cleanName("   "))
        assertEquals(ChannelEdits.MAX_NAME, ChannelEdits.cleanName("x".repeat(500))!!.length)
        var e = ChannelEdits()
        repeat(ChannelEdits.MAX_GROUPS + 5) { e = e.withGroup("G$it", "id$it") }
        assertEquals(ChannelEdits.MAX_GROUPS, e.groups.size)
        assertEquals(ChannelEdits(), ChannelEdits.parse("not json"))
        assertEquals(ChannelEdits(), ChannelEdits.parse("{\"groups\":[{\"id\":\"a\",\"name\":\"\"}]}"))
    }

    @Test fun customGroupReorder() {
        val e = ChannelEdits().withGroup("G", "g").addToGroup("g", "1").addToGroup("g", "4").addToGroup("g", "3")
            .moved("cg:g", listOf("1", "4", "3"), "3", -1)
        assertEquals(listOf("1", "3", "4"), e.groups[0].streamIds)
        assertEquals(e, e.moved("cg:g", listOf("1", "3", "4"), "1", -1)) // already first
    }

    // ---------------------------------------------------------------- reminders

    private fun r(i: Int, start: Long) = Reminder("s$i", "Demo $i", "Game $i", start, start + 3600)

    @Test fun remindersBoundedAndDue() {
        val now = 10_000L
        var l = ReminderList(emptyList())
        for (i in 0 until ReminderList.MAX) l = l.add(r(i, now + 1000 + i), now)!!
        assertEquals(50, l.items.size)
        assertNull("51st refused", l.add(r(99, now + 5000), now))
        assertNull("past refused", ReminderList(emptyList()).add(r(1, now - 1), now))
        assertNull("duplicate refused", l.add(r(0, now + 1000), now))
        assertNull(l.due(now))
        assertEquals("s0", l.due(now + 1000 - 30)?.streamId)
        assertEquals(1000L - ReminderList.LEAD_S, l.secondsToNext(now))
        // Fired ones go once their grace passes.
        assertEquals(49, l.remove("s0", now + 1000).items.size)
        assertTrue(l.pruned(now + 1000 + ReminderList.GRACE_S + 100).items.size < 50)
    }

    @Test fun reminderJsonRoundTripIsStableAndHoldsNoAddress() {
        val l = ReminderList(listOf(r(2, 500), r(1, 400)))
        val json = l.toJson()
        assertEquals(json, ReminderList.parse(json).toJson()) // unchanged list: same text, so no write
        assertFalse(json.contains("http"))
        assertEquals(listOf("s1", "s2"), ReminderList.parse(json).items.map { it.streamId })
        assertTrue(ReminderList.parse("[{\"id\":1}]").items.isEmpty())
    }

    @Test fun reminderAlarmTimesAndText() {
        val l = ReminderList(listOf(r(1, 1_000), r(2, 5_000)))
        assertEquals(880L, ReminderAlarm.nextAlarmSec(l, 0))
        assertEquals(4_880L, ReminderAlarm.nextAlarmSec(l, 900)) // the first is already announced
        assertEquals(listOf("s1"), ReminderAlarm.dueNow(l, 900).map { it.streamId })
        val (title, body) = ReminderAlarm.text(r(1, 1_000), 900)
        assertEquals("Game 1", title)
        assertEquals("Demo 1 · starts in 2 min", body)
    }

    // ---------------------------------------------------------------- stream info

    @Test fun streamInfoLinesNeverShowAnAddress() {
        val s = StreamInfo.Snapshot(1920, 1080, 59.94f, "video/avc", "avc1.640028", 6_000_000, "audio/ac3", null, 6, 48_000, 384_000, "eng",
            "c2.nvidia.avc.decoder", "c2.android.ac3", 7_200_000, 3, 4_200, BufferPreset.FAST, DecoderPref.SOFTWARE, 65_000)
        val lines = StreamInfo.lines(s).toMap()
        assertEquals("1920 × 1080 (1080) at 59.94 fps", lines["Resolution"])
        assertEquals("H.264 (AVC) · avc1.640028", lines["Video"])
        assertEquals("Dolby Digital (AC-3), 5.1, 48 kHz, eng", lines["Audio"])
        assertTrue(lines["Bitrate"]!!.startsWith("7.2 Mbps measured"))
        assertEquals("1:05 behind live", lines["Live"])
        // A decoder name or codec string that looks like an address is hidden.
        val sneaky = StreamInfo.lines(s.copy(videoDecoder = "http://host/live/user/pass/1.ts", videoCodecs = "http://x")).joinToString { it.second }
        assertFalse(sneaky.contains("://"))
        assertFalse(sneaky.contains("pass"))
    }

    @Test fun softwareDecodersFirst() {
        assertEquals(listOf("sw1", "sw2", "hw1", "hw2"), StreamTuning.softwareFirst(listOf("hw1", "sw1", "hw2", "sw2")) { it.startsWith("sw") })
    }

    // ---------------------------------------------------------------- manifest (threat-1.12 M7, M13)

    private val manifest by lazy { listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }.readText() }

    @Test fun manifestPermissionsAreExactlyTheKnownList() {
        val perms = Regex("""uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf(
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", // the second is removed (tools:node)
            "android.permission.WAKE_LOCK", "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "android.permission.CHANGE_WIFI_MULTICAST_STATE", "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.POST_NOTIFICATIONS", // 1.12 reminders, pending Anthony's OK
        ), perms)
        assertFalse(manifest.contains("SCHEDULE_EXACT_ALARM"))
        assertFalse(manifest.contains("USE_FULL_SCREEN_INTENT"))
        assertFalse(manifest.contains("RECEIVE_BOOT_COMPLETED"))
    }

    @Test fun reminderTargetsAreNotExported() {
        for (name in listOf(".ReminderActivity", ".ReminderReceiver")) {
            val tag = Regex("""<(activity|receiver) android:name="\Q$name\E"[^>]*>""").find(manifest)?.value
            assertNotNull(name, tag)
            assertTrue("$name must not be exported", tag!!.contains("""android:exported="false""""))
        }
    }

    @Test fun reminderIntentsAreImmutableAndCarryOnlyTheKey() {
        val src = listOf(File("src/main/java/me/proctor/shieldplayer/ReminderAlarm.kt"), File("app/src/main/java/me/proctor/shieldplayer/ReminderAlarm.kt")).first { it.exists() }.readText()
        val calls = Regex("""PendingIntent\.get(Activity|Broadcast|Service)\([^)]*\)[^\n]*\n[^\n]*""").findAll(src).map { it.value }.toList()
        assertEquals(2, calls.size)
        calls.forEach { assertTrue(it, it.contains("FLAG_IMMUTABLE")); assertFalse(it, it.contains("FLAG_MUTABLE")) }
        assertFalse(src.contains("getService("))
        // The receiver never starts an activity (Android 12+ trampoline block).
        val receiver = src.substringAfter("class ReminderReceiver").substringBefore("object PendingTune")
        assertFalse(receiver.contains("startActivity"))
        // MainActivity doesn't read any reminder extra (an outside app can't make it tune).
        val main = listOf(File("src/main/java/me/proctor/shieldplayer/MainActivity.kt"), File("app/src/main/java/me/proctor/shieldplayer/MainActivity.kt")).first { it.exists() }.readText()
        assertFalse(main.contains("EXTRA_KEY"))
        assertFalse(main.contains("PendingTune.key ="))
    }
}
