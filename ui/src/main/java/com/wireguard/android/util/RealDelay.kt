/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import android.graphics.Color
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Times a round trip through a config's tunnel. WireGuard runs one tunnel at a time, so
 * another config is not tested while connected: switching would take traffic off the VPN.
 */
object RealDelay {
    private var running = false

    /** What the list shows beside each config. */
    val results = HashMap<String, String>()
    val colors = HashMap<String, Int>()
    var onChange: (() -> Unit)? = null

    private val GREEN = Color.parseColor("#3DDC84")
    private val YELLOW = Color.parseColor("#FFC107")
    private val RED = Color.parseColor("#FF5252")

    fun test(context: Context, name: String) {
        val appContext = context.applicationContext
        if (running) {
            Toast.makeText(appContext, R.string.delay_busy, Toast.LENGTH_SHORT).show()
            return
        }
        running = true
        applicationScope.launch {
            try {
                run(appContext, name)
            } catch (e: Throwable) {
                Log.e("VoidWire/RealDelay", "Test failed: ${e.javaClass.simpleName}")
                Toast.makeText(appContext, ErrorMessages[e], Toast.LENGTH_LONG).show()
            } finally {
                running = false
            }
        }
    }

    private suspend fun run(context: Context, name: String) {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels()
        val tunnel = tunnels[name] ?: return
        if (tunnel.state == Tunnel.State.UP) {
            measureInto(context, name)
            return
        }
        if (tunnels.toList().any { it.state == Tunnel.State.UP }) {
            Toast.makeText(context, R.string.delay_disconnect_first, Toast.LENGTH_LONG).show()
            return
        }
        if (Application.getBackend() is GoBackend && VpnService.prepare(context) != null) {
            Toast.makeText(context, R.string.control_open_first, Toast.LENGTH_LONG).show()
            return
        }
        // Connect just for the test, then put everything back.
        val chosen = SubscriptionManager.chosen()
        show(name, "…")
        try {
            manager.setTunnelState(tunnel, Tunnel.State.UP)
            measureInto(context, name)
        } catch (e: Exception) {
            show(name, context.getString(R.string.delay_no_answer), RED)
            throw e
        } finally {
            if (tunnel.state == Tunnel.State.UP) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
            chosen?.let { SubscriptionManager.choose(it) }
        }
    }

    private suspend fun measureInto(context: Context, name: String) {
        show(name, "…")
        val millis = measure()
        if (millis == null) show(name, context.getString(R.string.delay_no_answer), RED)
        else show(name, "$millis ms", if (millis <= 250) GREEN else if (millis <= 600) YELLOW else RED)
    }

    private fun show(name: String, text: String, color: Int = Color.LTGRAY) {
        results[name] = text
        colors[name] = color
        onChange?.invoke()
    }

    // v2rayNG's "real delay": request generate_204 twice over one kept-alive connection and
    // show the faster. The second needs no new handshake, so it is close to one round trip.
    private suspend fun measure(): Long? {
        delay(300)
        return withContext(Dispatchers.IO) {
            probe("www.gstatic.com") ?: probe("www.google.com")
        }
    }

    private fun probe(host: String): Long? {
        var best: Long? = null
        try {
            var start = SystemClock.elapsedRealtime()
            Socket().use { plain ->
                plain.connect(InetSocketAddress(InetAddress.getByName(host), 443), 6000)
                plain.soTimeout = 6000
                val socket = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, 443, true) as SSLSocket
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.startHandshake()
                val input = socket.inputStream.bufferedReader(Charsets.ISO_8859_1)
                repeat(2) {
                    socket.outputStream.write("GET /generate_204 HTTP/1.1\r\nHost: $host\r\n\r\n".toByteArray())
                    socket.outputStream.flush()
                    val status = input.readLine() ?: throw IOException("Closed")
                    if (status.split(' ').getOrNull(1) != "204") throw IOException(status)
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val now = SystemClock.elapsedRealtime()
                    best = minOf(best ?: Long.MAX_VALUE, now - start)
                    start = now
                }
            }
        } catch (e: IOException) {
            // A first answer still counts if the second request fails.
        }
        return best
    }
}
