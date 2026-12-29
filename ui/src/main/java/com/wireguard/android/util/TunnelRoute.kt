/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import com.wireguard.android.Application
import com.wireguard.config.Config
import com.wireguard.config.InetEndpoint

/**
 * The two ways to a config's server: Direct uses the config's own endpoint, Tunnel goes
 * through a relay whose address replaces it. The saved config is never changed.
 */
object TunnelRoute {
    private val prefs by lazy { Application.get().getSharedPreferences("route", Context.MODE_PRIVATE) }
    private val comment = Regex("(?im)^[ \\t]*#[ \\t]*Tunnel[ \\t]*[=:][ \\t]*(\\S+)")

    var tunneled: Boolean
        get() = prefs.getBoolean("tunneled", false)
        set(value) = prefs.edit().putBoolean("tunneled", value).apply()

    /** The config whose test figures the switch shows. */
    var lastTested: String?
        get() = prefs.getString("last", null)
        set(value) = prefs.edit().putString("last", value).apply()

    /** The relay as "host:port"; the last one entered serves configs that have none of their own. */
    fun address(name: String?): String? =
        name?.let { prefs.getString("address.$it", null) } ?: prefs.getString("address", null)

    /** False if [text] is not "host:port". */
    fun setAddress(name: String?, text: String): Boolean {
        val address = text.trim()
        try {
            InetEndpoint.parse(address)
        } catch (e: Exception) {
            return false
        }
        prefs.edit().apply {
            putString("address", address)
            if (name != null) putString("address.$name", address)
        }.apply()
        return true
    }

    /** Takes the address from a line such as "# Tunnel = 1.2.3.4:443" in an imported config. */
    fun readComment(name: String?, configText: String) {
        comment.find(configText)?.let { setAddress(name, it.groupValues[1]) }
    }

    /** [config] as it should be started now. */
    fun apply(name: String, config: Config): Config {
        val address = address(name)
        if (!tunneled || address == null) return config
        val text = config.toWgQuickString().replace(Regex("(?m)^Endpoint = .*$")) { "Endpoint = $address" }
        return Config.parse(text.byteInputStream())
    }

    fun ping(name: String, tunneled: Boolean): String? = prefs.getString("ping.$tunneled.$name", null)

    fun setPing(name: String, tunneled: Boolean, value: String) =
        prefs.edit().putString("ping.$tunneled.$name", value).apply()
}
