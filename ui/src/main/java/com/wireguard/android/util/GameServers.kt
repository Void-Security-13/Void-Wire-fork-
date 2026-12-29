/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.tabs.TabLayout
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicIntegerArray

/**
 * A searchable list of popular games, the installed ones on their own tab. Picking one estimates
 * the ping in that game through the connected tunnel: a game puts a player in the region nearest
 * the exit, so the best of the regions is reported. Few games publish a server to test; the
 * others are timed to a data centre in the region.
 */
object GameServers {
    private const val SAMPLES = 5

    private class Server(val title: Int, val host: String, val port: Int = 443)
    private class Result(val ping: Long, val jitter: Long, val lost: Int)

    /** [keywords] are what else a search may be typed as; [packages] are the game's Android apps. */
    private class Game(val name: String, val keywords: String, val servers: List<Server>, vararg val packages: String)

    private val europe = Server(R.string.game_europe, "dynamodb.eu-central-1.amazonaws.com")
    private val india = Server(R.string.game_india, "dynamodb.ap-south-1.amazonaws.com")
    private val asia = Server(R.string.game_asia, "dynamodb.ap-southeast-1.amazonaws.com")
    private val america = Server(R.string.game_america, "dynamodb.us-east-1.amazonaws.com")

    private val mobile = listOf(europe, india, asia, america)

    /** Android games only. */
    private val games = listOf(
        Game("8 Ball Pool", "بیلیارد ایت بال", mobile, "com.miniclip.eightballpool"),
        Game("Albion Online", "آلبیون", mobile, "com.albiononline"),
        Game("Among Us", "امانگ اس", mobile, "com.innersloth.spacemafia"),
        Game("Arena Breakout", "آرنا بریک اوت", mobile, "com.proximabeta.mf.uamo"),
        Game("Arena of Valor", "aov ارنا اف والور", mobile, "com.ngame.allstar.eu", "com.garena.game.kgvn"),
        Game("Asphalt Legends", "asphalt 9 آسفالت", mobile, "com.gameloft.android.ANMP.GloftA9HM"),
        Game("Black Desert Mobile", "بلک دزرت", mobile, "com.pearlabyss.blackdesertm.gl"),
        Game("Blood Strike", "بلاد استرایک", mobile, "com.netease.newspike"),
        Game("Boom Beach", "بوم بیچ", mobile, "com.supercell.boombeach"),
        Game("Brawl Stars", "براول استارز", mobile, "com.supercell.brawlstars"),
        Game("Call of Duty: Mobile", "cod کالاف دیوتی موبایل", mobile, "com.activision.callofduty.shooter", "com.garena.game.codm"),
        Game("Car Parking Multiplayer", "کار پارکینگ", mobile, "com.olzhas.carparking.multyplayer"),
        Game("CarX Street", "کار ایکس استریت", mobile, "com.carxtech.sr"),
        Game("Chess.com", "شطرنج", mobile, "com.chess"),
        Game("Clash of Clans", "coc کلش اف کلنز کلش", mobile, "com.supercell.clashofclans"),
        Game("Clash Royale", "کلش رویال", mobile, "com.supercell.clashroyale"),
        Game("Critical Ops", "کریتیکال اپس", mobile, "com.criticalforceentertainment.criticalops"),
        Game("Delta Force", "دلتا فورس", mobile, "com.proxima.dfm"),
        Game("Diablo Immortal", "دیابلو", mobile, "com.blizzard.diablo.immortal"),
        Game("Dream League Soccer", "dls دریم لیگ", mobile, "com.firsttouchgames.dls7"),
        Game("EA SPORTS FC Mobile", "fifa فیفا", mobile, "com.ea.gp.fifamobile"),
        Game("eFootball", "pes پی اس فوتبال", mobile, "jp.konami.pesam"),
        Game("Farlight 84", "فارلایت", mobile, "com.miraclegames.farlight84"),
        Game("Fortnite", "فورتنایت", listOf(
            Server(R.string.game_fortnite_me, "ping-me.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_eu, "ping-eu.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_asia, "ping-asia.ds.on.epicgames.com"),
            Server(R.string.game_fortnite_us, "ping-nae.ds.on.epicgames.com")
        ), "com.epicgames.fortnite"),
        Game("Free Fire", "فری فایر", mobile, "com.dts.freefireth", "com.dts.freefiremax"),
        Game("Genshin Impact", "گنشین", mobile, "com.miHoYo.GenshinImpact"),
        Game("Hay Day", "هی دی", mobile, "com.supercell.hayday"),
        Game("Hearthstone", "هارث استون", mobile, "com.blizzard.wtcg.hearthstone"),
        Game("Honkai: Star Rail", "هونکای", mobile, "com.HoYoverse.hkrpgoversea"),
        Game("Honor of Kings", "hok آنر اف کینگز", mobile, "com.levelinfinite.sgameGlobal"),
        Game("Last War: Survival", "لست وار", mobile, "com.fun.lastwar.gp"),
        Game("Lords Mobile", "لردز موبایل", mobile, "com.igg.android.lordsmobile"),
        Game("Ludo King", "منچ لودو", mobile, "com.ludo.king"),
        Game("Marvel SNAP", "مارول اسنپ", mobile, "com.nvsgames.snap"),
        Game("Minecraft", "ماینکرفت ماین کرافت", mobile, "com.mojang.minecraftpe"),
        Game("Mobile Legends", "mlbb موبایل لجندز", mobile, "com.mobile.legends"),
        Game("Mortal Kombat", "مورتال کامبت", mobile, "com.wb.goog.mkx"),
        Game("Pokémon GO", "pokemon پوکمون گو", mobile, "com.nianticlabs.pokemongo"),
        Game("Pokémon UNITE", "pokemon پوکمون یونایت", mobile, "jp.pokemon.pokemonunite"),
        Game("PUBG Mobile", "bgmi پابجی موبایل", mobile, "com.tencent.ig", "com.pubg.imobile", "com.pubg.krmobile", "com.vng.pubgmobile", "com.rekoo.pubgm"),
        Game("Rainbow Six Mobile", "r6 رینبو", mobile, "com.ubisoft.rainbowsixmobile.r6.fps.pvp.shooter"),
        Game("Real Racing 3", "ریل ریسینگ", mobile, "com.ea.games.r3_row"),
        Game("Rise of Kingdoms", "رایز اف کینگدامز", mobile, "com.lilithgame.roc.gp"),
        Game("Roblox", "روبلاکس", mobile, "com.roblox.client"),
        Game("Rocket League Sideswipe", "راکت لیگ", mobile, "com.Psyonix.RL2D"),
        Game("Shadow Fight Arena", "شادو فایت", mobile, "com.nekki.shadowfightarena"),
        Game("Standoff 2", "استنداف", mobile, "com.axlebolt.standoff2"),
        Game("State of Survival", "استیت اف سروایوال", mobile, "com.kingsgroup.sos"),
        Game("Stumble Guys", "استامبل گایز", mobile, "com.kitkagames.fallbuddies"),
        Game("T3 Arena", "تی تری", mobile, "com.xd.t3.global"),
        Game("War Thunder Mobile", "وار تاندر", mobile, "com.gaijingames.wtm"),
        Game("Whiteout Survival", "وایت اوت", mobile, "com.gof.global"),
        Game("Wild Rift", "lol لیگ اف لجندز وایلد ریفت", mobile, "com.riotgames.league.wildrift"),
        Game("World of Tanks Blitz", "wot ورلد اف تانکس", mobile, "net.wargaming.wot.blitz"),
        Game("Wuthering Waves", "ودرینگ ویوز", mobile, "com.kurogame.wutheringwaves.global"),
        Game("Yu-Gi-Oh! Master Duel", "یوگی او", mobile, "jp.konami.masterduel"),
        Game("Zenless Zone Zero", "زنلس زون زیرو", mobile, "com.HoYoverse.Nap")
    )

    /** The games, installed or all of them, narrowed as the user types. */
    fun show(context: Context) {
        val icons = HashMap<Game, Drawable>()
        for (game in games) installedIcon(context, game)?.let { icons[game] = it }
        var onlyInstalled = icons.isNotEmpty()
        var query = ""
        val density = context.resources.displayMetrics.density

        val rows = object : ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, ArrayList<String>()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val size = (36 * density).toInt()
                // Icons only on the installed tab; the full list is names.
                val icon = if (onlyInstalled) games.firstOrNull { it.name == getItem(position) }?.let { icons[it] } else null
                icon?.setBounds(0, 0, size, size)
                row.setCompoundDrawablesRelative(icon, null, null, null)
                row.compoundDrawablePadding = size / 3
                return row
            }
        }
        val empty = TextView(context).apply {
            gravity = Gravity.CENTER
            text = context.getString(R.string.game_none_installed)
        }

        fun refresh() {
            rows.setNotifyOnChange(false)
            rows.clear()
            rows.addAll(games.filter {
                (!onlyInstalled || it in icons) && (it.name.contains(query, true) || it.keywords.contains(query, true))
            }.map { it.name })
            rows.notifyDataSetChanged()
            empty.text = context.getString(if (query.isEmpty()) R.string.game_none_installed else R.string.game_not_found)
        }

        val tabs = TabLayout(context).apply {
            addTab(newTab().setText(R.string.game_tab_installed), onlyInstalled)
            addTab(newTab().setText(R.string.game_tab_all), !onlyInstalled)
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    onlyInstalled = tab.position == 0
                    refresh()
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
        }
        val search = EditText(context).apply {
            hint = context.getString(R.string.game_search)
            isSingleLine = true
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(text: Editable?) {
                query = text?.toString()?.trim().orEmpty()
                refresh()
            }

            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        val list = ListView(context).apply {
            adapter = rows
            setOnItemClickListener { _, _, position, _ ->
                games.firstOrNull { it.name == rows.getItem(position) }?.let { test(context, it) }
            }
        }
        val content = FrameLayout(context).apply {
            addView(list)
            addView(empty)
        }
        list.emptyView = empty
        refresh()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = (16 * density).toInt()
            setPadding(side, 0, side, 0)
            addView(tabs, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(search, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            // A fixed height, so the window does not jump while searching.
            addView(content, LinearLayout.LayoutParams.MATCH_PARENT, (context.resources.displayMetrics.heightPixels * 0.5).toInt())
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.game_servers)
            .setView(panel)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The icon of the game as installed on this phone, or null without the app. */
    private fun installedIcon(context: Context, game: Game): Drawable? {
        for (name in game.packages) {
            try {
                return context.packageManager.getApplicationIcon(name)
            } catch (e: PackageManager.NameNotFoundException) {
                // Not installed.
            }
        }
        return null
    }

    /** Times every region at once and reports the best one; closing the window stops the test. */
    private fun test(context: Context, game: Game) {
        val density = context.resources.displayMetrics.density
        val bar = LinearProgressIndicator(context).apply { max = 100 }
        val status = TextView(context).apply {
            text = context.getString(R.string.game_testing_percent, 0)
            textSize = 15f
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = (24 * density).toInt()
            setPadding(side, side / 2, side, 0)
            addView(bar, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = side / 2
            })
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(game.name)
            .setView(ScrollView(context).apply { addView(panel) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
        // No OK until there is a result; Back still stops the test.
        val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        ok.visibility = View.GONE
        dialog.setCanceledOnTouchOutside(false)
        fun finish(text: String) {
            bar.visibility = View.GONE
            status.text = text
            ok.visibility = View.VISIBLE
        }
        val job = applicationScope.launch {
            val up = Application.getTunnelManager().getTunnels().firstOrNull { it.state == Tunnel.State.UP }
            if (up == null) {
                finish(context.getString(R.string.game_connect_first))
                return@launch
            }
            // How many of each region's samples are over, answered or not.
            val counts = AtomicIntegerArray(game.servers.size)
            val progress = launch {
                while (true) {
                    val percent = (0 until counts.length()).sumOf { counts.get(it) } * 100 / (counts.length() * SAMPLES)
                    bar.setProgressCompat(percent, true)
                    status.text = context.getString(R.string.game_testing_percent, percent)
                    delay(100)
                }
            }
            val best = game.servers.mapIndexed { i, server ->
                async {
                    val result = measure(server) { if (counts.get(i) < SAMPLES) counts.incrementAndGet(i) }
                    counts.set(i, SAMPLES)
                    result?.let { server to it }
                }
            }
                .awaitAll()
                .filterNotNull()
                // A region that drops packets loses to one that does not.
                .minWithOrNull(compareBy({ it.second.lost }, { it.second.ping }))
            progress.cancel()
            finish(
                if (best == null) context.getString(R.string.delay_no_answer)
                else {
                    val (server, result) = best
                    val light = when {
                        result.lost == 0 && result.ping <= 100 -> "🟢"
                        result.lost <= 1 && result.ping <= 180 -> "🟡"
                        else -> "🔴"
                    }
                    "$light ${context.getString(R.string.game_in_game, result.ping)}\n" +
                        context.getString(R.string.game_figures, result.jitter, result.lost, SAMPLES) + "\n\n" +
                        context.getString(R.string.game_with_vpn, up.name) + "\n" +
                        context.getString(R.string.game_region, context.getString(server.title)) + "\n\n" +
                        context.getString(R.string.game_note)
                }
            )
        }
        dialog.setOnDismissListener { job.cancel() }
    }

    private suspend fun measure(server: Server, sampled: () -> Unit): Result? = withContext(Dispatchers.IO) {
        // A real ping where the server answers one, otherwise the time to open a connection.
        var times = ping(server.host, sampled)
        if (times.isEmpty()) {
            val opened = ArrayList<Long>()
            for (i in 0 until SAMPLES) {
                ensureActive()
                val time = connect(server.host, server.port)
                sampled()
                if (time != null) opened.add(time) else if (i == 0) break
            }
            times = opened
        }
        if (times.isEmpty()) return@withContext null
        val median = times.sorted()[times.size / 2]
        Result(median, times.sumOf { kotlin.math.abs(it - median) } / times.size, SAMPLES - times.size)
    }

    private fun ping(host: String, sampled: () -> Unit): List<Long> = try {
        val process = ProcessBuilder("/system/bin/ping", "-n", "-c", "$SAMPLES", "-i", "0.3", "-W", "2", "-w", "8", host)
            .redirectErrorStream(true).start()
        // "-w" ends it, so reading to the end cannot hang.
        val time = Regex("time=([0-9.]+) ?ms")
        val times = ArrayList<Long>()
        process.inputStream.bufferedReader().forEachLine { line ->
            time.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
                times.add(it.toLong())
                sampled()
            }
        }
        times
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
