/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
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
 * A searchable list of popular games. Picking one times the way to where it is hosted, over
 * whatever connection is up. Few games publish a server to test; the others are timed to a
 * data centre in their region.
 */
object GameServers {
    private const val SAMPLES = 5

    private class Server(val title: Int, val host: String, val port: Int = 443)
    private class Result(val ping: Long, val jitter: Long, val lost: Int)

    /** [keywords] are what else a search may be typed as. */
    private class Game(val name: String, val keywords: String, val servers: List<Server>)

    private val europe = Server(R.string.game_europe, "dynamodb.eu-central-1.amazonaws.com")
    private val india = Server(R.string.game_india, "dynamodb.ap-south-1.amazonaws.com")
    private val asia = Server(R.string.game_asia, "dynamodb.ap-southeast-1.amazonaws.com")
    private val america = Server(R.string.game_america, "dynamodb.us-east-1.amazonaws.com")

    private val pc = listOf(europe, asia, america)
    private val mobile = listOf(europe, india, asia)

    private val games = listOf(
        Game("Apex Legends", "اپکس", pc),
        Game("Arena Breakout", "آرنا بریک اوت", mobile),
        Game("Battlefield", "بتلفیلد", pc),
        Game("Brawl Stars", "براول استارز", mobile),
        Game("Call of Duty: Mobile", "cod کالاف دیوتی موبایل کالاف", mobile),
        Game("Call of Duty: Warzone", "cod کالاف دیوتی وارزون کالاف", pc),
        Game("Clash of Clans", "coc کلش اف کلنز کلش", mobile),
        Game("Clash Royale", "کلش رویال", mobile),
        Game("Counter-Strike 2", "cs2 csgo کانتر", pc),
        Game("Dead by Daylight", "دد بای دیلایت", pc),
        Game("Destiny 2", "دستینی", pc),
        Game("Diablo IV", "دیابلو", pc),
        Game("Dota 2", "دوتا", pc),
        Game("EA FC", "fifa فیفا", pc),
        Game("eFootball", "pes پی اس فوتبال", mobile),
        Game("Escape from Tarkov", "تارکوف", pc),
        Game("Fortnite", "فورتنایت", listOf(
            Server(R.string.game_fortnite_me, "ping-me.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_eu, "ping-eu.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_asia, "ping-asia.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_us, "ping-nae.ds.on.epicgames.com")
        )),
        Game("Free Fire", "فری فایر", mobile),
        Game("Genshin Impact", "گنشین", pc),
        Game("GTA Online", "جی تی ای", pc),
        Game("Honkai: Star Rail", "هونکای", pc),
        Game("League of Legends", "lol لیگ اف لجندز", pc),
        Game("League of Legends: Wild Rift", "وایلد ریفت", mobile),
        Game("Marvel Rivals", "مارول رایولز", pc),
        Game("Minecraft (Hypixel)", "ماینکرفت ماین کرافت", listOf(Server(R.string.game_minecraft, "mc.hypixel.net", 25565))),
        Game("Mobile Legends", "mlbb موبایل لجندز", mobile),
        Game("Overwatch 2", "اورواچ", pc),
        Game("PUBG: Battlegrounds", "پابجی", pc),
        Game("PUBG Mobile", "bgmi پابجی موبایل", mobile),
        Game("Rainbow Six Siege", "r6 رینبو", pc),
        Game("Roblox", "روبلاکس", pc),
        Game("Rocket League", "راکت لیگ", pc),
        Game("Rust", "راست", pc),
        Game("Standoff 2", "استنداف", mobile),
        Game("The Finals", "فاینالز", pc),
        Game("Valorant", "ولورانت والورانت", listOf(europe, india, asia, america)),
        Game("War Thunder", "وار تاندر", pc),
        Game("World of Tanks", "ورلد اف تانکس", pc),
        Game("World of Warcraft", "wow وارکرفت", pc)
    )

    /** The list of games, narrowed as the user types. */
    fun show(context: Context) {
        val names = ArrayAdapter(context, android.R.layout.simple_list_item_1, ArrayList(games.map { it.name }))
        val search = EditText(context).apply {
            hint = context.getString(R.string.game_search)
            isSingleLine = true
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(text: Editable?) {
                val query = text?.toString()?.trim().orEmpty()
                names.setNotifyOnChange(false)
                names.clear()
                names.addAll(games.filter { it.name.contains(query, true) || it.keywords.contains(query, true) }.map { it.name })
                names.notifyDataSetChanged()
            }

            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        val density = context.resources.displayMetrics.density
        val list = ListView(context).apply {
            adapter = names
            setOnItemClickListener { _, _, position, _ ->
                games.firstOrNull { it.name == names.getItem(position) }?.let { test(context, it) }
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = (16 * density).toInt()
            setPadding(side, 0, side, 0)
            addView(search, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            // A fixed height, so the window does not jump while searching.
            addView(list, LinearLayout.LayoutParams.MATCH_PARENT, (context.resources.displayMetrics.heightPixels * 0.5).toInt())
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.game_servers)
            .setView(panel)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Fills in one server after another; closing the window stops the test. */
    private fun test(context: Context, game: Game) {
        val results = arrayOfNulls<Result>(game.servers.size)
        val done = BooleanArray(game.servers.size)
        var header = context.getString(R.string.game_testing)

        fun report() = buildString {
            append(header).append("\n\n")
            for ((i, server) in game.servers.withIndex()) {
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
                append('\n')
            }
            if (game.servers.any { it === europe || it === asia }) append(context.getString(R.string.game_note))
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(game.name)
            .setMessage(report())
            .setPositiveButton(android.R.string.ok, null)
            .show()
        val job = applicationScope.launch {
            val up = Application.getTunnelManager().getTunnels().firstOrNull { it.state == Tunnel.State.UP }
            header = if (up == null) context.getString(R.string.game_without_vpn)
            else context.getString(R.string.game_with_vpn, up.name)
            for ((i, server) in game.servers.withIndex()) {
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
