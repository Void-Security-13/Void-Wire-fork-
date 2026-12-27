/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.content.SharedPreferences
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object SubscriptionManager {
    private const val AUTO_UPDATE_INTERVAL = 60 * 60 * 1000L
    private const val MAX_BODY = 512 * 1024
    private val mutex = Mutex()

    private val prefs
        get() = Application.get().getSharedPreferences("subscription", Context.MODE_PRIVATE)

    var url: String
        get() = prefs.getString("url", "").orEmpty()
        set(value) {
            val address = value.trim()
            val editor = prefs.edit().putString("url", address).putLong("updated", 0)
            if (address != url) editor.remove("used").remove("total").remove("expire")
            editor.apply()
        }

    /** Traffic in bytes and expiry in epoch seconds; zero total or expiry means unlimited. */
    data class Usage(val used: Long, val total: Long, val expire: Long)

    // Tunnel traffic seen on this phone, so the figures move between two panel reports.
    private var counted = 0L
    private var countedAtReport = 0L

    fun addTraffic(bytes: Long) {
        counted += bytes
    }

    /** The panel's figure plus what has passed through the tunnel since it was read. */
    val usedNow: Long
        get() = (usage?.used ?: 0) + (counted - countedAtReport)

    val usage: Usage?
        get() = if (prefs.contains("total")) Usage(prefs.getLong("used", 0), prefs.getLong("total", 0), prefs.getLong("expire", 0)) else null

    fun observe(listener: SharedPreferences.OnSharedPreferenceChangeListener, register: Boolean) {
        if (register) prefs.registerOnSharedPreferenceChangeListener(listener)
        else prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private fun saveUsage(header: String?) {
        val values = header?.split(';')?.associate {
            it.substringBefore('=').trim().lowercase() to (it.substringAfter('=', "").trim().toLongOrNull() ?: 0)
        } ?: return
        countedAtReport = counted
        prefs.edit()
            .putLong("used", (values["upload"] ?: 0) + (values["download"] ?: 0))
            .putLong("total", values["total"] ?: 0)
            .putLong("expire", values["expire"] ?: 0)
            .apply()
        UsageAlerts.check(Application.get())
    }

    fun isDue() = url.isNotEmpty() && System.currentTimeMillis() - prefs.getLong("updated", 0) > AUTO_UPDATE_INTERVAL

    /**
     * Fetches the subscription and applies it. Existing tunnels are kept if anything fails.
     * With [allowReconnect], a failed fetch is retried with the running tunnels switched off,
     * because a dead server would otherwise block the request that brings its replacement.
     */
    suspend fun update(allowReconnect: Boolean): Int = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            val address = url
            require(address.startsWith("https://")) { Application.get().getString(R.string.subscription_https_only) }
            val manager = Application.getTunnelManager()
            val entries = try {
                fetch(address)
            } catch (e: IOException) {
                val running = manager.getTunnels().filter { it.state == Tunnel.State.UP }
                if (!allowReconnect || running.isEmpty()) throw e
                withContext(NonCancellable) {
                    for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
                    try {
                        fetch(address)
                    } finally {
                        for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.UP)
                    }
                }
            }
            apply(entries)
            prefs.edit().putLong("updated", System.currentTimeMillis()).apply()
            entries.size
        }
    }

    /** Reads only the usage figures; tunnels are left alone. */
    suspend fun refreshUsage(): Unit = withContext(Dispatchers.IO) {
        val address = url
        if (!address.startsWith("https://")) return@withContext
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "VoidWire")
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IOException("HTTP ${connection.responseCode}")
            saveUsage(connection.getHeaderField("Subscription-Userinfo"))
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun fetch(address: String): List<SubscriptionParser.Entry> = withContext(Dispatchers.IO) {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "VoidWire")
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IOException("HTTP ${connection.responseCode}")
            // Saved first: an expired account returns no configs but still reports its usage.
            saveUsage(connection.getHeaderField("Subscription-Userinfo"))
            val body = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    body.write(buffer, 0, read)
                    if (body.size() > MAX_BODY) throw IOException("Response too large")
                }
            }
            val entries = SubscriptionParser.parse(body.toString("UTF-8"))
            require(entries.isNotEmpty()) { Application.get().getString(R.string.subscription_empty) }
            entries
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun apply(entries: List<SubscriptionParser.Entry>) {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels()
        // Parse everything first, so a bad entry changes nothing.
        val configs = entries.map { Config.parse(it.config.byteInputStream()) }
        val owned = JSONObject(prefs.getString("tunnels", "{}")!!)
        val result = JSONObject()
        val seen = HashMap<String, Int>()
        val claimed = HashSet<String>()
        for ((index, entry) in entries.withIndex()) {
            val occurrence = (seen[entry.privateKey] ?: 0) + 1
            seen[entry.privateKey] = occurrence
            val id = hash(entry.privateKey) + "#" + occurrence
            var tunnel: ObservableTunnel? = owned.optString(id).let { if (it.isEmpty()) null else tunnels[it] }
            if (tunnel == null) {
                // The user may have renamed it.
                tunnel = tunnels.toList().firstOrNull {
                    it.name !in claimed && it.getConfigAsync().`interface`.keyPair.privateKey.toBase64() == entry.privateKey
                }
            }
            if (tunnel == null) {
                tunnel = manager.create(freeName(entry.remark) { tunnels.containsKey(it) }, configs[index])
            } else {
                val clean = stripUsage(tunnel.name)
                if (clean != tunnel.name && clean.isNotEmpty() && !tunnels.containsKey(clean))
                    manager.setTunnelName(tunnel, clean)
                val old = tunnel.getConfigAsync()
                val merged = keepAppFilters(old, configs[index])
                if (old != merged) manager.setTunnelConfig(tunnel, merged)
            }
            claimed.add(tunnel.name)
            result.put(id, tunnel.name)
            // Saved as we go, so an error part way through leaves nothing orphaned.
            owned.put(id, tunnel.name)
            prefs.edit().putString("tunnels", owned.toString()).apply()
        }
        for (key in owned.keys().asSequence().toList()) {
            val name = owned.getString(key)
            if (!result.has(key) && name !in claimed) tunnels[name]?.let { manager.delete(it) }
        }
        prefs.edit().putString("tunnels", result.toString()).apply()
    }

    private fun keepAppFilters(old: Config, new: Config): Config {
        val source = new.`interface`
        val builder = Interface.Builder()
            .setKeyPair(source.keyPair)
            .addAddresses(source.addresses)
            .addDnsServers(source.dnsServers)
            .addDnsSearchDomains(source.dnsSearchDomains)
            .excludeApplications(old.`interface`.excludedApplications)
            .includeApplications(old.`interface`.includedApplications)
        source.mtu.ifPresent { builder.setMtu(it) }
        return Config.Builder().setInterface(builder.build()).addPeers(new.peers).build()
    }

    private val usageSuffix = Regex("([-_.]+([0-9]+([.][0-9]+)?(B|KB|MB|GB|TB)|[0-9]+[DHM]))+[-_.]*$", RegexOption.IGNORE_CASE)

    private fun stripUsage(name: String) = name.replace(usageSuffix, "")

    private fun freeName(remark: String, taken: (String) -> Boolean): String {
        val base = stripUsage(remark.replace(Regex("[^a-zA-Z0-9_=+.-]+"), "-").trim('-', '.')).trim('-', '.')
            .take(Tunnel.NAME_MAX_LENGTH).ifEmpty { "VoidWire" }
        var name = base
        var number = 2
        while (taken(name)) {
            val suffix = "-${number++}"
            name = base.take(Tunnel.NAME_MAX_LENGTH - suffix.length) + suffix
        }
        return name
    }

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }
}
