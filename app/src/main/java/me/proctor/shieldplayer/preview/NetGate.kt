package me.proctor.shieldplayer.preview

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketImpl
import java.net.SocketImplFactory

/** Thrown by every network entry point while previewing. An IOException, so callers' ordinary failure paths take it. */
class PreviewOffline(what: String) : IOException("preview: no network ($what)")

/**
 * 1.37: the one network switch. Two layers, so one missed caller can't leak:
 *
 * 1. [check] at every transport (Xtream, ESPN, hub HTTP, NSD, the setup and phone sign-in servers, images, TMDB, IMDb,
 *    Netflix Top 10, Where to watch, subtitles, the extra guide, updates). It runs before any DNS lookup.
 * 2. [lockProcess], in the preview process only: every java.net.Socket and ServerSocket (TCP) and every
 *    java.net.DatagramSocket and MulticastSocket (UDP) gets an implementation that refuses to bind, connect or send,
 *    so even a caller that skipped [check] gets no traffic through java.net.
 *
 * What the lock can't reach (second opinion #4), and what covers it instead:
 * - java.nio channels (SocketChannel, DatagramChannel) don't use the java.net factories. Nothing in the app opens one;
 *   PreviewNetTest's source check fails if that changes.
 * - DNS (InetAddress.getByName) has no hook. Every transport's [check] runs before its lookup, and the soak fails on
 *   any lookup of an app host.
 * - WebView (trailers) is Chromium's own network stack. TrailerHost refuses at [allowed] before loading anything.
 * - mDNS goes through the system's mdnsd. [check] in SyncManager's NSD calls covers it.
 * The emulator soak (tools/soak_tv.py --preview) captures all traffic, port 5353 included, from before preview starts.
 */
object NetGate {
    /** Refusals at the gate, by transport (tests and the soak read these). */
    val refusals = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Sockets refused by the process lock: something got past every gate. Must stay 0. */
    @Volatile var socketRefusals = 0
        private set

    private fun note(what: String) { refusals.merge(what, 1, Int::plus) }

    @Throws(PreviewOffline::class)
    fun check(what: String) {
        if (Preview.active) { note(what); throw PreviewOffline(what) }
    }

    /** True when the network may be used; for callers that skip quietly instead of throwing. */
    fun allowed(what: String): Boolean = if (Preview.active) { note(what); false } else true

    @Volatile private var locked = false

    @Synchronized fun lockProcess() {
        if (locked) return
        locked = true
        val f = SocketImplFactory { RefusingSocketImpl() }
        runCatching { java.net.Socket.setSocketImplFactory(f) }
        runCatching { java.net.ServerSocket.setSocketFactory(f) }
        @Suppress("DEPRECATION")
        runCatching { java.net.DatagramSocket.setDatagramSocketImplFactory { RefusingDatagramImpl() } }
    }

    /** A UDP socket that can't do anything. */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private class RefusingDatagramImpl : java.net.DatagramSocketImpl() {
        private fun no(): Nothing { socketRefusals++; throw PreviewOffline("datagram") }
        override fun create() {}
        override fun bind(lport: Int, laddr: InetAddress?) = no()
        override fun send(p: java.net.DatagramPacket?) = no()
        override fun peek(i: InetAddress?): Int = no()
        override fun peekData(p: java.net.DatagramPacket?): Int = no()
        override fun receive(p: java.net.DatagramPacket?) = no()
        override fun setTTL(ttl: Byte) {}
        override fun getTTL(): Byte = 0
        override fun setTimeToLive(ttl: Int) {}
        override fun getTimeToLive(): Int = 0
        override fun join(inetaddr: InetAddress?) = no()
        override fun leave(inetaddr: InetAddress?) = no()
        override fun joinGroup(mcastaddr: SocketAddress?, netIf: java.net.NetworkInterface?) = no()
        override fun leaveGroup(mcastaddr: SocketAddress?, netIf: java.net.NetworkInterface?) = no()
        override fun close() {}
        override fun setOption(optID: Int, value: Any?) {}
        override fun getOption(optID: Int): Any? = null
        override fun connect(address: InetAddress?, port: Int) = no()
    }

    /** A socket that can't do anything. */
    private class RefusingSocketImpl : SocketImpl() {
        private fun no(): Nothing { socketRefusals++; throw PreviewOffline("socket") }
        override fun create(stream: Boolean) {}
        override fun connect(host: String?, port: Int) = no()
        override fun connect(address: InetAddress?, port: Int) = no()
        override fun connect(address: SocketAddress?, timeout: Int) = no()
        override fun bind(host: InetAddress?, port: Int) = no()
        override fun listen(backlog: Int) = no()
        override fun accept(s: SocketImpl?) = no()
        override fun getInputStream(): InputStream = no()
        override fun getOutputStream(): OutputStream = no()
        override fun available(): Int = 0
        override fun close() {}
        override fun sendUrgentData(data: Int) = no()
        override fun setOption(optID: Int, value: Any?) {}
        override fun getOption(optID: Int): Any? = null
    }
}
