package com.ignacio.cofre.runtime

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * What Cofre Touch reports about the player: one UDP datagram to 127.0.0.1:[PORT] per change and a heartbeat each
 * second (`CofreTouch.publish`). Format version 1 is one line of `key=value` pairs; unknown keys are ignored and
 * another version is refused. The overlay uses it for the action buttons, the interact chip and the close button;
 * without it (vanilla, or the mod gone quiet for [STALE_MS]) gestures fall back to mouse clicks.
 */
internal data class TouchState(
    /** none, block or entity. */
    val target: String = "none",
    /** Using the target does something (open a chest, trade, ride…). */
    val interactable: Boolean = false,
    val mainHand: String = "empty",
    val offHand: String = "empty",
    /** survival, creative, adventure, spectator, or none (no world yet). */
    val gameMode: String = "none",
    val attackIcon: String = "sword",
    val useIcon: String = "use",
    /** The entity's extra action for Bedrock's interact chip (trade, ride, feed…), or null. */
    val hint: String? = null,
    val screenOpen: Boolean = false,
    /** none, container, chat, sign, book or other. */
    val screenKind: String = "none",
    val guiScale: Int? = null,
    /** A container screen's panel in GUI pixels: left, top, width, height. */
    val panel: List<Int>? = null,
    /** A text field or chat takes typing. */
    val typing: Boolean = false,
    /** A container screen with a side-panel search (JEI, EMI, REI) whose focus the mod can't see. */
    val sideSearch: Boolean = false,
) {
    companion object {
        const val PORT = 47821
        const val STALE_MS = 3000L

        /** Parses `v=1 t=block i=1 m=food …`, or null for another version. */
        fun parse(datagram: String): TouchState? {
            val fields = datagram.trim().split(' ').mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) null else pair.substring(0, eq) to pair.substring(eq + 1)
            }.toMap()
            if (fields["v"] != "1") return null
            fun text(key: String) = fields[key]?.takeIf { it.isNotEmpty() }
            val d = TouchState()
            return TouchState(
                target = text("t") ?: d.target,
                interactable = fields["i"] == "1",
                mainHand = text("m") ?: d.mainHand,
                offHand = text("o") ?: d.offHand,
                gameMode = text("g") ?: d.gameMode,
                attackIcon = text("a") ?: d.attackIcon,
                useIcon = text("u") ?: d.useIcon,
                hint = text("h")?.takeIf { it != "-" },
                screenOpen = fields["s"] == "1",
                screenKind = text("k") ?: d.screenKind,
                guiScale = text("gs")?.toIntOrNull()?.takeIf { it > 0 },
                panel = text("p")?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 },
                typing = fields["tf"] == "1",
                sideSearch = fields["xs"] == "1",
            )
        }
    }
}

/**
 * Listens for Cofre Touch's datagrams on loopback, in the `:game` process (the game's JVM runs in it). [onState] runs
 * on the main thread with each new state, and with null once the mod has been quiet for [TouchState.STALE_MS].
 */
internal class TouchStateChannel(private val onState: (TouchState?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var socket: DatagramSocket? = null

    fun start() {
        if (running) return
        running = true
        thread(name = "cofre-touch-state", isDaemon = true) { listen() }
    }

    fun stop() {
        running = false
        socket?.close()
    }

    private fun listen() {
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getLoopbackAddress(), TouchState.PORT))
                soTimeout = 1000
            }
        } catch (e: Exception) {
            Log.w(TAG, "[Cofre] touch state unavailable: ${e.javaClass.simpleName}")
            return
        }
        socket = s
        Log.i(TAG, "[Cofre] touch state listening port=${TouchState.PORT}")
        val buffer = ByteArray(2048)
        var last: TouchState? = null
        var lastAt = 0L
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                s.receive(packet)
            } catch (_: SocketTimeoutException) {
                if (last != null && SystemClock.elapsedRealtime() - lastAt > TouchState.STALE_MS) {
                    last = null
                    Log.i(TAG, "[Cofre] touch state lost")
                    main.post { onState(null) }
                }
                continue
            } catch (_: Exception) {
                break // closed
            }
            val state = TouchState.parse(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
            lastAt = SystemClock.elapsedRealtime()
            if (last == null) Log.i(TAG, "[Cofre] touch state connected") // no payload: it says what the player aims at
            if (state != last) {
                last = state
                main.post { onState(state) }
            }
        }
        s.close()
    }
}
