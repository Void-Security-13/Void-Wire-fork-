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
import com.wireguard.android.model.ObservableTunnel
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
    val busy get() = running

    /** What the best-route test is doing now, or null when it is not running. */
    var progress: String? = null
        private set

    private const val SAMPLES = 5
    private const val DIRECT_ADVANTAGE = 10

    /** How one way to the internet did: [tunnel] is null for the direct way. */
    private class Route(val tunnel: ObservableTunnel?, val time: Long, val jitter: Long, val lost: Int)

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

    /**
     * Times the direct way and every config several times, then connects the best one, or
     * nothing if the direct way is best. [report] gets the text to show the user.
     */
    fun bestRoute(context: Context, report: (String) -> Unit) {
        val appContext = context.applicationContext
        if (running) {
            Toast.makeText(appContext, R.string.delay_busy, Toast.LENGTH_SHORT).show()
            return
        }
        running = true
        applicationScope.launch {
            try {
                runBest(context)?.let(report)
            } catch (e: Throwable) {
                Log.e("VoidWire/RealDelay", "Best route failed: ${e.javaClass.simpleName}")
                Toast.makeText(appContext, ErrorMessages[e], Toast.LENGTH_LONG).show()
            } finally {
                progress = null
                running = false
            }
        }
    }

    private suspend fun runBest(context: Context): String? {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels().toList()
        if (tunnels.isEmpty()) {
            Toast.makeText(context, R.string.best_no_config, Toast.LENGTH_LONG).show()
            return null
        }
        if (Application.getBackend() is GoBackend && VpnService.prepare(context) != null) {
            Toast.makeText(context, R.string.control_open_first, Toast.LENGTH_LONG).show()
            return null
        }
        val previous = tunnels.firstOrNull { it.state == Tunnel.State.UP }
        val chosen = SubscriptionManager.chosen()
        // The direct way can only be timed with the VPN off.
        progress = context.getString(R.string.best_testing, context.getString(R.string.best_direct))
        if (previous != null) {
            manager.setTunnelState(previous, Tunnel.State.DOWN)
            delay(1000)
        }
        val routes = ArrayList<Route?>()
        routes.add(sample(null))
        for (tunnel in tunnels) {
            progress = context.getString(R.string.best_testing, tunnel.name)
            show(tunnel.name, "…")
            var route: Route? = null
            try {
                manager.setTunnelState(tunnel, Tunnel.State.UP)
                route = sample(tunnel)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("VoidWire/RealDelay", "Config failed: ${e.javaClass.simpleName}")
            } finally {
                if (tunnel.state == Tunnel.State.UP) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
            }
            routes.add(route)
            if (route == null) show(tunnel.name, context.getString(R.string.delay_no_answer), RED)
            else show(tunnel.name, "${route.time} ms", color(route.time))
        }

        // Stability first (fewest lost answers), then low and steady ping. A config has to
        // be clearly better than the direct way to be chosen over it.
        val best = routes.filterNotNull().minWithOrNull(
            compareBy<Route> { it.lost }.thenBy { it.time + it.jitter + if (it.tunnel == null) 0 else DIRECT_ADVANTAGE })
        val lines = StringBuilder()
        for ((index, route) in routes.withIndex()) {
            val name = if (index == 0) context.getString(R.string.best_direct) else tunnels[index - 1].name
            lines.append(if (route != null && route === best) "✔ " else "• ").append(name).append(":\n     ")
            lines.append(if (route == null) context.getString(R.string.delay_no_answer)
                else context.getString(R.string.best_figures, route.time, route.jitter, route.lost, SAMPLES))
            lines.append('\n')
        }
        lines.append('\n')
        val target = if (best == null) previous else best.tunnel
        if (target == null) {
            chosen?.let { SubscriptionManager.choose(it) }
            lines.append(context.getString(if (best == null) R.string.best_none else R.string.best_is_direct))
        } else {
            manager.setTunnelState(target, Tunnel.State.UP)
            lines.append(if (best == null) context.getString(R.string.best_none)
                else context.getString(R.string.best_connected, target.name))
        }
        return lines.toString()
    }

    /** Null when nothing answers. */
    private suspend fun sample(tunnel: ObservableTunnel?): Route? {
        val times = ArrayList<Long>()
        for (i in 0 until SAMPLES) {
            val time = measure()
            if (time != null) times.add(time)
            // Nothing answered at all: do not wait for the other tries.
            else if (i == 0) break
        }
        if (times.isEmpty()) return null
        val median = times.sorted()[times.size / 2]
        val jitter = times.sumOf { kotlin.math.abs(it - median) } / times.size
        return Route(tunnel, median, jitter, SAMPLES - times.size)
    }

    private fun color(millis: Long) = if (millis <= 250) GREEN else if (millis <= 600) YELLOW else RED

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
        else show(name, "$millis ms", color(millis))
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
