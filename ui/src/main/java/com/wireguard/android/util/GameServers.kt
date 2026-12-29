/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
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

/**
 * A searchable list of popular games. Picking one times the way to where it is hosted, over
 * whatever connection is up. Few games publish a server to test; the others are timed to a
 * data centre in their region.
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

    /** The list of games, narrowed as the user types. */
    fun show(context: Context) {
        val icons = HashMap<String, Drawable>()
        val names = object : ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, ArrayList(games.map { it.name })) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val name = getItem(position)
                val game = games.firstOrNull { it.name == name } ?: return row
                val size = (36 * context.resources.displayMetrics.density).toInt()
                val icon = icons.getOrPut(game.name) { icon(context, game) }
                icon.setBounds(0, 0, size, size)
                row.setCompoundDrawablesRelative(icon, null, null, null)
                row.compoundDrawablePadding = size / 3
                return row
            }
        }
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

    /**
     * The icon of the game as installed on this phone. Without the app, a coloured badge with
     * the first letter.
     */
    private fun icon(context: Context, game: Game): Drawable {
        for (name in game.packages) {
            try {
                return context.packageManager.getApplicationIcon(name)
            } catch (e: PackageManager.NameNotFoundException) {
                // Not installed.
            }
        }
        return Badge(game.name.take(1).uppercase(), Color.HSVToColor(floatArrayOf((game.name.hashCode() and 0xffff) % 360f, 0.65f, 0.6f)))
    }

    private class Badge(private val letter: String, color: Int) : Drawable() {
        private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            canvas.drawCircle(x, y, bounds.width() / 2f, circle)
            text.textSize = bounds.height() * 0.5f
            canvas.drawText(letter, x, y - (text.ascent() + text.descent()) / 2, text)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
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
        val process = ProcessBuilder("/system/bin/ping", "-n", "-c", "$SAMPLES", "-i", "0.3", "-W", "2", "-w", "8", host)
            .redirectErrorStream(true).start()
        // "-w" ends it, so reading to the end cannot hang.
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
