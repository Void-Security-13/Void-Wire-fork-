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
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Any number of subscription links, each owning its own tunnels and usage figures. */
object SubscriptionManager {
    private const val AUTO_UPDATE_INTERVAL = 60 * 60 * 1000L
    private const val MAX_BODY = 512 * 1024
    private val mutex = Mutex()

    private val prefs by lazy {
        Application.get().getSharedPreferences("subscription", Context.MODE_PRIVATE).also { migrate(it) }
    }

    /** Traffic in bytes and expiry in epoch seconds; zero total or expiry means unlimited. */
    data class Usage(val used: Long, val total: Long, val expire: Long)

    data class Subscription(val url: String, val name: String, val usage: Usage?)

    // Versions up to 1.0.9 kept a single link.
    private fun migrate(store: SharedPreferences) {
        val url = store.getString("url", "").orEmpty()
        if (store.contains("subs") || url.isEmpty()) return
        val entry = JSONObject().put("url", url).put("tunnels", JSONObject(store.getString("tunnels", "{}")!!))
        if (store.contains("total"))
            entry.put("used", store.getLong("used", 0)).put("total", store.getLong("total", 0)).put("expire", store.getLong("expire", 0))
        store.edit().putString("subs", JSONArray().put(entry).toString()).remove("url").remove("tunnels").apply()
    }

    private fun entries(): List<JSONObject> {
        val array = JSONArray(prefs.getString("subs", "[]"))
        return List(array.length()) { array.getJSONObject(it) }
    }

    private fun store(list: List<JSONObject>) {
        prefs.edit().putString("subs", JSONArray(list).toString()).apply()
    }

    // Updates and the background usage check both write, so every change goes through here.
    @Synchronized
    private fun modify(url: String, change: (JSONObject) -> Unit) {
        val list = entries()
        list.firstOrNull { it.getString("url") == url }?.let { change(it); store(list) }
    }

    private fun toSubscription(entry: JSONObject): Subscription {
        val url = entry.getString("url")
        val tunnels = entry.optJSONObject("tunnels")
        val first = tunnels?.keys()?.asSequence()?.firstOrNull()?.let { tunnels.getString(it) }
        val usage = if (entry.has("total")) Usage(entry.optLong("used"), entry.optLong("total"), entry.optLong("expire")) else null
        return Subscription(url, first ?: url.substringAfter("://").substringBefore('/'), usage)
    }

    fun list(): List<Subscription> = entries().map { toSubscription(it) }

    /** The subscription shown on screen. */
    fun current(): Subscription? {
        val all = list()
        val selected = prefs.getString("selected", null)
        return all.firstOrNull { it.url == selected } ?: all.firstOrNull()
    }

    fun select(url: String) {
        prefs.edit().putString("selected", url).remove("chosen").apply()
    }

    /** The config the user last tapped or connected, highlighted in the list. */
    fun chosen(): String? = prefs.getString("chosen", null)

    /** True when that config came from no link, so there are no figures to show for it. */
    fun chosenWithoutSubscription(): Boolean {
        val name = chosen() ?: return false
        return ownerOf(name) == null && list().isNotEmpty()
    }

    /** Puts the figures of the link that owns [tunnel] on screen. */
    fun choose(tunnel: String) {
        val owner = ownerOf(tunnel)
        if (owner != null) select(owner)
        prefs.edit().putString("chosen", tunnel).apply()
    }

    fun selectNext() {
        val all = list()
        if (all.size < 2) return
        val index = all.indexOfFirst { it.url == current()?.url }
        select(all[(index + 1) % all.size].url)
    }

    @Synchronized
    fun add(address: String): String {
        val url = address.trim()
        require(url.startsWith("https://")) { Application.get().getString(R.string.subscription_https_only) }
        val list = entries()
        if (list.none { it.getString("url") == url }) store(list + JSONObject().put("url", url))
        select(url)
        return url
    }

    /** Forgets a link and deletes the tunnels it created. */
    suspend fun remove(url: String) = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            val entry = entries().firstOrNull { it.getString("url") == url } ?: return@withContext
            val manager = Application.getTunnelManager()
            val tunnels = manager.getTunnels()
            val owned = entry.optJSONObject("tunnels") ?: JSONObject()
            for (key in owned.keys().asSequence().toList())
                tunnels[owned.getString(key)]?.let { manager.delete(it) }
            synchronized(this@SubscriptionManager) { store(entries().filter { it.getString("url") != url }) }
        }
    }

    private fun ownerOf(tunnel: String): String? = entries().firstOrNull { entry ->
        val owned = entry.optJSONObject("tunnels")
        owned != null && owned.keys().asSequence().any { owned.getString(it) == tunnel }
    }?.getString("url")

    // Tunnel traffic seen on this phone, so the figures move between two panel reports.
    private val pending = HashMap<String, Long>()
    private var activeTunnel: String? = null
    private var activeUrl: String? = null

    /** Called while a tunnel is up; switching tunnels brings its subscription on screen. */
    fun setActiveTunnel(name: String?) {
        if (name == activeTunnel) return
        activeTunnel = name
        activeUrl = name?.let { ownerOf(it) }
        name?.let { choose(it) }
    }

    fun addTraffic(bytes: Long) {
        val url = activeUrl ?: return
        pending[url] = (pending[url] ?: 0) + bytes
    }

    /** The panel's figure plus what has passed through the tunnel since it was read. */
    fun usedNow(subscription: Subscription): Long = (subscription.usage?.used ?: 0) + (pending[subscription.url] ?: 0)

    fun observe(listener: SharedPreferences.OnSharedPreferenceChangeListener, register: Boolean) {
        if (register) prefs.registerOnSharedPreferenceChangeListener(listener)
        else prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private fun saveUsage(url: String, header: String?) {
        val values = header?.split(';')?.associate {
            it.substringBefore('=').trim().lowercase() to (it.substringAfter('=', "").trim().toLongOrNull() ?: 0)
        } ?: return
        modify(url) {
            it.put("used", (values["upload"] ?: 0) + (values["download"] ?: 0))
                .put("total", values["total"] ?: 0)
                .put("expire", values["expire"] ?: 0)
        }
        pending.remove(url)
        UsageAlerts.check(Application.get())
    }

    fun isDue() = entries().any { System.currentTimeMillis() - it.optLong("updated") > AUTO_UPDATE_INTERVAL }

    /**
     * Fetches every subscription (or only [only]) and applies it. Tunnels are kept when a fetch fails.
     * With [allowReconnect], a failed fetch is retried with the running tunnels switched off,
     * because a dead server would otherwise block the request that brings its replacement.
     */
    suspend fun update(allowReconnect: Boolean, only: String? = null): Int = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            var count = 0
            var failure: Exception? = null
            for (url in entries().map { it.getString("url") }.filter { only == null || it == only }) {
                try {
                    count += updateOne(url, allowReconnect)
                } catch (e: IOException) {
                    failure = e
                } catch (e: IllegalArgumentException) {
                    failure = e
                }
            }
            failure?.let { throw it }
            count
        }
    }

    private suspend fun updateOne(url: String, allowReconnect: Boolean): Int {
        val manager = Application.getTunnelManager()
        val fetched = try {
            fetch(url)
        } catch (e: IOException) {
            val running = manager.getTunnels().filter { it.state == Tunnel.State.UP }
            if (!allowReconnect || running.isEmpty()) throw e
            withContext(NonCancellable) {
                for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
                try {
                    fetch(url)
                } finally {
                    for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.UP)
                }
            }
        }
        apply(url, fetched)
        modify(url) { it.put("updated", System.currentTimeMillis()) }
        return fetched.size
    }

    private fun <T> request(url: String, read: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "VoidWire")
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IOException("HTTP ${connection.responseCode}")
            // Saved first: an expired account returns no configs but still reports its usage.
            saveUsage(url, connection.getHeaderField("Subscription-Userinfo"))
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    /** Reads only the usage figures; tunnels are left alone. */
    suspend fun refreshUsage(url: String): Unit = withContext(Dispatchers.IO) { request(url) {} }

    private suspend fun fetch(url: String): List<SubscriptionParser.Entry> = withContext(Dispatchers.IO) {
        request(url) { connection ->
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
            val found = SubscriptionParser.parse(body.toString("UTF-8"))
            require(found.isNotEmpty()) { Application.get().getString(R.string.subscription_empty) }
            found
        }
    }

    private suspend fun apply(url: String, fetched: List<SubscriptionParser.Entry>) {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels()
        // Parse everything first, so a bad entry changes nothing.
        val configs = fetched.map { Config.parse(it.config.byteInputStream()) }
        val all = entries()
        val owned = all.firstOrNull { it.getString("url") == url }?.optJSONObject("tunnels") ?: JSONObject()
        // Tunnels of the other links are never touched.
        val others = all.filter { it.getString("url") != url }.flatMap { entry ->
            val map = entry.optJSONObject("tunnels") ?: JSONObject()
            map.keys().asSequence().map { map.getString(it) }.toList()
        }.toSet()
        val result = JSONObject()
        val seen = HashMap<String, Int>()
        val claimed = HashSet<String>()
        for ((index, entry) in fetched.withIndex()) {
            val occurrence = (seen[entry.privateKey] ?: 0) + 1
            seen[entry.privateKey] = occurrence
            val id = hash(entry.privateKey) + "#" + occurrence
            var tunnel: ObservableTunnel? = owned.optString(id).let { if (it.isEmpty()) null else tunnels[it] }
            if (tunnel == null) {
                // The user may have renamed it.
                tunnel = tunnels.toList().firstOrNull {
                    it.name !in claimed && it.name !in others &&
                        it.getConfigAsync().`interface`.keyPair.privateKey.toBase64() == entry.privateKey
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
            modify(url) { it.put("tunnels", owned) }
        }
        for (key in owned.keys().asSequence().toList()) {
            val name = owned.getString(key)
            if (!result.has(key) && name !in claimed) tunnels[name]?.let { manager.delete(it) }
        }
        modify(url) { it.put("tunnels", result) }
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

    internal fun freeName(remark: String, taken: (String) -> Boolean): String {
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
