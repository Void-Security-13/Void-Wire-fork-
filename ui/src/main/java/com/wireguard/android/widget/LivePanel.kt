/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.widget

import android.content.Context
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.TextView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.util.RealDelay
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.TunnelRoute
import com.wireguard.android.util.ErrorMessages
import com.wireguard.android.util.SpeedTest
import com.wireguard.android.util.applicationScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/** Connection state, duration and live traffic of the running tunnel, with a speed test and the best-route test. */
class LivePanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private var job: Job? = null
    private var last: Sample? = null
    private var test: Job? = null
    private var tested: String? = null
    private var showingRoute = false

    private data class Sample(val name: String, val rx: Long, val tx: Long, val at: Long)

    init {
        LayoutInflater.from(context).inflate(R.layout.live_panel, this, true)
        show(R.string.live_disconnected, R.color.live_off, 0, 0, "")
        clearResult()
        findViewById<View>(R.id.live_speed).setOnClickListener { runTest() }
        findViewById<View>(R.id.live_best).setOnClickListener {
            RealDelay.bestRoute(context, ::showRoutes)
            showBest()
        }
        findViewById<MaterialButtonToggleGroup>(R.id.live_route).addOnButtonCheckedListener { _, id, checked ->
            if (checked && !showingRoute) chooseRoute(id == R.id.live_tunnel)
        }
        // A long press on Tunnel changes the relay's address.
        findViewById<View>(R.id.live_tunnel).setOnLongClickListener {
            askAddress { if (TunnelRoute.tunneled) reconnect() }
            true
        }
        showRoute(null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        job = applicationScope.launch {
            while (isActive) {
                if (windowVisibility == View.VISIBLE) tick()
                delay(1000)
            }
        }
    }

    override fun onDetachedFromWindow() {
        job?.cancel()
        test?.cancel()
        super.onDetachedFromWindow()
    }

    private fun showRoutes(report: String) {
        // The screen may have been closed while the test ran.
        if (!isAttachedToWindow) {
            Toast.makeText(context.applicationContext, report, Toast.LENGTH_LONG).show()
            return
        }
        showBest()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.best_route)
            .setMessage(report)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** The switch, with what the last test measured each way. */
    private fun showRoute(up: String?) {
        val name = up ?: TunnelRoute.lastTested
        showingRoute = true
        findViewById<MaterialButtonToggleGroup>(R.id.live_route).apply {
            val wanted = if (TunnelRoute.tunneled) R.id.live_tunnel else R.id.live_direct
            if (checkedButtonId != wanted) check(wanted)
        }
        showingRoute = false
        for ((id, tunneled) in listOf(R.id.live_direct to false, R.id.live_tunnel to true)) {
            val label = context.getString(if (tunneled) R.string.route_tunnel else R.string.route_direct)
            val ping = name?.let { TunnelRoute.ping(it, tunneled) }
            findViewById<TextView>(id).apply {
                text = if (ping == null) label else "$label  \u2066$ping\u2069"
                isEnabled = RealDelay.progress == null
            }
        }
    }

    private fun chooseRoute(tunneled: Boolean) {
        val set = {
            TunnelRoute.tunneled = tunneled
            reconnect()
        }
        if (tunneled && TunnelRoute.address(upName() ?: TunnelRoute.lastTested) == null) {
            showRoute(upName())
            askAddress(set)
        } else set()
    }

    private fun upName() = last?.name

    private fun askAddress(then: () -> Unit) {
        val name = upName() ?: TunnelRoute.lastTested
        val input = EditText(context).apply {
            hint = "1.2.3.4:443"
            textDirection = View.TEXT_DIRECTION_LTR
            isSingleLine = true
            setText(TunnelRoute.address(name).orEmpty())
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.route_address)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (TunnelRoute.setAddress(name, input.text.toString())) then()
                else Toast.makeText(context, R.string.route_address_bad, Toast.LENGTH_LONG).show()
                showRoute(upName())
            }
            .show()
    }

    /** A running tunnel is started again, so that it takes the other way. */
    private fun reconnect() {
        applicationScope.launch {
            try {
                val manager = Application.getTunnelManager()
                val tunnel = manager.getTunnels().firstOrNull { it.state == Tunnel.State.UP }
                if (tunnel != null) {
                    manager.setTunnelState(tunnel, Tunnel.State.DOWN)
                    manager.setTunnelState(tunnel, Tunnel.State.UP)
                }
            } catch (e: Throwable) {
                Toast.makeText(context, ErrorMessages[e], Toast.LENGTH_LONG).show()
            }
        }
        showRoute(upName())
    }

    private fun showBest() {
        findViewById<TextView>(R.id.live_best).apply {
            val progress = RealDelay.progress
            text = progress ?: context.getString(R.string.best_route_button)
            isEnabled = progress == null
        }
    }

    private suspend fun tick() {
        showBest()
        try {
            val manager = Application.getTunnelManager()
            val tunnel: ObservableTunnel? = manager.getTunnels().firstOrNull { it.state == Tunnel.State.UP }
            showRoute(tunnel?.name)
            if (tunnel == null) {
                last = null
                SubscriptionManager.setActiveTunnel(null)
                if (tested != null) {
                    test?.cancel()
                    clearResult()
                }
                show(R.string.live_disconnected, R.color.live_off, 0, 0, "")
                return
            }
            SubscriptionManager.setActiveTunnel(tunnel.name)
            if (tested != null && tested != tunnel.name) {
                test?.cancel()
                clearResult()
            }
            val statistics = manager.getTunnelStatistics(tunnel)
            val now = Sample(tunnel.name, statistics.totalRx(), statistics.totalTx(), SystemClock.elapsedRealtime())
            val before = last?.takeIf { it.name == now.name && now.at > it.at }
            last = now
            if (before != null)
                SubscriptionManager.addTraffic((now.rx - before.rx + now.tx - before.tx).coerceAtLeast(0))
            val down = before?.let { (now.rx - it.rx).coerceAtLeast(0) * 1000 / (now.at - it.at) } ?: 0
            val up = before?.let { (now.tx - it.tx).coerceAtLeast(0) * 1000 / (now.at - it.at) } ?: 0
            // WireGuard renews its handshake every two minutes while traffic flows.
            val handshake = statistics.peers().maxOfOrNull { statistics.peer(it)?.latestHandshakeEpochMillis ?: 0 } ?: 0
            val alive = handshake > 0 && System.currentTimeMillis() - handshake < 180_000
            val duration = DateUtils.formatElapsedTime((now.at - tunnel.upSince) / 1000)
            if (alive) show(R.string.live_connected, R.color.live_on, down, up, duration)
            else show(R.string.live_waiting, R.color.live_wait, down, up, duration)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            last = null
        }
    }

    private fun show(status: Int, color: Int, down: Long, up: Long, duration: String) {
        findViewById<TextView>(R.id.live_status).apply {
            setText(status)
            setTextColor(ContextCompat.getColor(context, color))
        }
        findViewById<TextView>(R.id.live_time).text = duration
        findViewById<TextView>(R.id.live_down).text = speed(down)
        findViewById<TextView>(R.id.live_up).text = speed(up)
    }

    private fun runTest() {
        if (test?.isActive == true || RealDelay.progress != null) return
        test = applicationScope.launch {
            val running = coroutineContext[Job]
            try {
                val tunnel = Application.getTunnelManager().getTunnels().firstOrNull { it.state == Tunnel.State.UP }
                if (tunnel == null) {
                    hint(context.getString(R.string.speed_connect_first))
                    return@launch
                }
                tested = tunnel.name
                hint(context.getString(R.string.speed_testing_download))
                val down = SpeedTest.download()
                hint(context.getString(R.string.speed_testing_upload))
                val up = SpeedTest.upload()
                hint("⚡ \u2066↓ ${mbps(down)}   ↑ ${mbps(up)}\u2069")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                hint(context.getString(R.string.speed_failed))
            } finally {
                if (test === running) test = null
            }
        }
    }

    private fun clearResult() {
        test = null
        tested = null
        hint("")
    }

    private fun hint(text: String) = findViewById<TextView>(R.id.live_hint).run {
        this.text = text
        visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun speed(bytes: Long) =
        if (bytes >= 1024 * 1024) String.format(Locale.US, "%.1f MB/s", bytes / (1024.0 * 1024))
        else String.format(Locale.US, "%.0f KB/s", bytes / 1024.0)

    private fun mbps(value: Double) = String.format(Locale.US, if (value < 10) "%.1f Mbps" else "%.0f Mbps", value)
}
