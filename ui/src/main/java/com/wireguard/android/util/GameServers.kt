/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.os.SystemClock
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Ping, jitter and loss to where popular games are hosted, over whatever connection is up.
 * Few games publish a server to test; the others are timed to a data centre in their region.
 */
object GameServers {
    private const val SAMPLES = 5

    private class Server(val title: Int, val games: String?, val host: String, val port: Int = 443)
    private class Result(val ping: Long, val jitter: Long, val lost: Int)

    private val servers = listOf(
        Server(R.string.game_fortnite_me, null, "ping-me.ds.on.epicgames.com"),
        Server(R.string.game_fortnite_eu, null, "ping-eu.ds.on.epicgames.com"),
        Server(R.string.game_minecraft, null, "mc.hypixel.net", 25565),
        Server(R.string.game_europe, "Valorant · CS2 · Dota 2 · Call of Duty · Warzone · Apex · PUBG · League of Legends · " +
            "Overwatch 2 · Rainbow Six · EA FC · Rocket League · Roblox", "dynamodb.eu-central-1.amazonaws.com"),
        Server(R.string.game_india, "Valorant · PUBG Mobile (BGMI) · Free Fire", "dynamodb.ap-south-1.amazonaws.com"),
        Server(R.string.game_asia, "PUBG Mobile · Mobile Legends · Free Fire · Clash of Clans · Brawl Stars",
            "dynamodb.ap-southeast-1.amazonaws.com"),
        Server(R.string.game_america, "Call of Duty · Fortnite · Apex · Valorant", "dynamodb.us-east-1.amazonaws.com")
    )

    /** Shows the list and fills it in one server after another; closing it stops the test. */
    fun show(context: Context) {
        val results = arrayOfNulls<Result>(servers.size)
        val done = BooleanArray(servers.size)
        var header = ""

        fun report() = buildString {
            append(header).append("\n\n")
            for ((i, server) in servers.withIndex()) {
                val result = results[i]
                append(
                    when {
                        !done[i] -> "⏳"
                        result == null -> "⚫"
                        result.lost == 0 && result.ping <= 100 -> "🟢"
                        result.lost <= 1 && result.ping <= 180 -> "🟡"
                        else -> "🔴"
                    }
                ).append(' ').append(context.getString(server.title)).append('\n')
                if (result != null) append(context.getString(R.string.game_figures, result.ping, result.jitter, result.lost, SAMPLES)).append('\n')
                else if (done[i]) append(context.getString(R.string.delay_no_answer)).append('\n')
                server.games?.let { append('\u2066').append(it).append('\u2069').append('\n') }
                append('\n')
            }
            append(context.getString(R.string.game_note))
        }

        header = context.getString(R.string.game_testing)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.game_servers)
            .setMessage(report())
            .setPositiveButton(android.R.string.ok, null)
            .show()
        val job = applicationScope.launch {
            val up = Application.getTunnelManager().getTunnels().firstOrNull { it.state == Tunnel.State.UP }
            header = if (up == null) context.getString(R.string.game_without_vpn)
            else context.getString(R.string.game_with_vpn, up.name)
            for ((i, server) in servers.withIndex()) {
                dialog.setMessage(report())
                results[i] = measure(server)
                done[i] = true
            }
            dialog.setMessage(report())
        }
        dialog.setOnDismissListener { job.cancel() }
    }

    private suspend fun measure(server: Server): Result? = withContext(Dispatchers.IO) {
        // A real ping where the server answers one, otherwise the time to open a connection.
        var times = ping(server.host)
        if (times.isEmpty()) {
            val opened = ArrayList<Long>()
            for (i in 0 until SAMPLES) {
                ensureActive()
                val time = connect(server.host, server.port)
                if (time != null) opened.add(time) else if (i == 0) break
            }
            times = opened
        }
        if (times.isEmpty()) return@withContext null
        val median = times.sorted()[times.size / 2]
        Result(median, times.sumOf { kotlin.math.abs(it - median) } / times.size, SAMPLES - times.size)
    }

    private fun ping(host: String): List<Long> = try {
        val process = ProcessBuilder("/system/bin/ping", "-n", "-c", "$SAMPLES", "-i", "0.3", "-W", "2", host)
            .redirectErrorStream(true).start()
        if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroy()
        val time = Regex("time=([0-9.]+) ?ms")
        process.inputStream.bufferedReader().readLines()
            .mapNotNull { time.find(it)?.groupValues?.get(1)?.toDoubleOrNull()?.toLong() }
    } catch (e: IOException) {
        emptyList()
    }

    private fun connect(host: String, port: Int): Long? = try {
        // The name is looked up first, so only the connection is timed.
        val address = InetSocketAddress(host, port)
        Socket().use { socket ->
            val start = SystemClock.elapsedRealtime()
            socket.connect(address, 3000)
            SystemClock.elapsedRealtime() - start
        }
    } catch (e: IOException) {
        null
    }
}
