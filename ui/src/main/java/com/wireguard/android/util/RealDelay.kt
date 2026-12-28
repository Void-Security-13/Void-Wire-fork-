/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.net.VpnService
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Times a small web request through the tunnel. WireGuard runs one tunnel at a time: while
 * connected only that config is measured, so traffic never leaves the VPN for a test.
 */
object RealDelay {
    private const val PROBE = "https://www.gstatic.com/generate_204"
    private var running = false

    /** What the list shows beside each config. */
    val results = HashMap<String, String>()
    var onChange: (() -> Unit)? = null

    fun test(context: Context) {
        val appContext = context.applicationContext
        if (running) {
            Toast.makeText(appContext, R.string.delay_busy, Toast.LENGTH_SHORT).show()
            return
        }
        running = true
        applicationScope.launch {
            try {
                run(appContext)
            } catch (e: Throwable) {
                Log.e("VoidWire/RealDelay", "Test failed: ${e.javaClass.simpleName}")
                Toast.makeText(appContext, ErrorMessages[e], Toast.LENGTH_LONG).show()
            } finally {
                running = false
            }
        }
    }

    private suspend fun run(context: Context) {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels().toList()
        results.clear()
        val connected = tunnels.firstOrNull { it.state == Tunnel.State.UP }
        if (connected != null) {
            measureInto(context, connected.name)
            return
        }
        if (tunnels.isEmpty()) return
        if (Application.getBackend() is GoBackend && VpnService.prepare(context) != null) {
            Toast.makeText(context, R.string.control_open_first, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, R.string.delay_testing_all, Toast.LENGTH_LONG).show()
        val chosen = SubscriptionManager.chosen()
        try {
            for (tunnel in tunnels) {
                // The user connected something meanwhile: leave it alone.
                if (manager.getTunnels().toList().any { it.state == Tunnel.State.UP }) break
                try {
                    manager.setTunnelState(tunnel, Tunnel.State.UP)
                    measureInto(context, tunnel.name)
                } catch (e: Exception) {
                    show(tunnel.name, context.getString(R.string.delay_no_answer))
                } finally {
                    if (tunnel.state == Tunnel.State.UP) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
                }
            }
        } finally {
            chosen?.let { SubscriptionManager.choose(it) }
        }
    }

    private suspend fun measureInto(context: Context, name: String) {
        show(name, "…")
        val millis = measure()
        show(name, if (millis == null) context.getString(R.string.delay_no_answer) else "$millis ms")
    }

    private fun show(name: String, text: String) {
        results[name] = text
        onChange?.invoke()
    }

    // The first request pays for the handshake and name lookup; the second one is timed.
    private suspend fun measure(): Long? {
        delay(300)
        return withContext(Dispatchers.IO) {
            try {
                request()
                val start = SystemClock.elapsedRealtime()
                request()
                SystemClock.elapsedRealtime() - start
            } catch (e: IOException) {
                null
            }
        }
    }

    private fun request() {
        val connection = URL(PROBE).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.useCaches = false
            connection.setRequestProperty("Connection", "close")
            if (connection.responseCode != HttpURLConnection.HTTP_NO_CONTENT) throw IOException("HTTP ${connection.responseCode}")
        } finally {
            connection.disconnect()
        }
    }
}
