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
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.util.RealDelay
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.SpeedTest
import com.wireguard.android.util.applicationScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/** Connection state and duration of the running tunnel, with an on-demand speed test through it. */
class LivePanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private var job: Job? = null
    private var last: Sample? = null
    private var test: Job? = null
    private var tested: String? = null

    private data class Sample(val name: String, val rx: Long, val tx: Long, val at: Long)

    init {
        LayoutInflater.from(context).inflate(R.layout.live_panel, this, true)
        show(R.string.live_disconnected, R.color.live_off, "")
        clearResult()
        findViewById<View>(R.id.live_test).setOnClickListener { runTest() }
        findViewById<View>(R.id.live_best).setOnClickListener {
            RealDelay.bestRoute(context, ::showRoutes)
            showBest()
        }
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
            if (tunnel == null) {
                last = null
                SubscriptionManager.setActiveTunnel(null)
                if (tested != null) {
                    test?.cancel()
                    clearResult()
                }
                show(R.string.live_disconnected, R.color.live_off, "")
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
            // WireGuard renews its handshake every two minutes while traffic flows.
            val handshake = statistics.peers().maxOfOrNull { statistics.peer(it)?.latestHandshakeEpochMillis ?: 0 } ?: 0
            val alive = handshake > 0 && System.currentTimeMillis() - handshake < 180_000
            val duration = DateUtils.formatElapsedTime((now.at - tunnel.upSince) / 1000)
            if (alive) show(R.string.live_connected, R.color.live_on, duration)
            else show(R.string.live_waiting, R.color.live_wait, duration)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            last = null
        }
    }

    private fun show(status: Int, color: Int, duration: String) {
        findViewById<TextView>(R.id.live_status).apply {
            setText(status)
            setTextColor(ContextCompat.getColor(context, color))
        }
        findViewById<TextView>(R.id.live_time).text = duration
    }

    private fun runTest() {
        if (test?.isActive == true || RealDelay.progress != null) return
        test = applicationScope.launch {
            val running = coroutineContext[Job]
            try {
                val tunnel = Application.getTunnelManager().getTunnels().firstOrNull { it.state == Tunnel.State.UP }
                if (tunnel == null) {
                    hint(R.string.speed_connect_first)
                    return@launch
                }
                tested = tunnel.name
                result(R.id.live_down, "…")
                result(R.id.live_up, "")
                hint(R.string.speed_testing_download)
                val down = SpeedTest.download()
                result(R.id.live_down, mbps(down))
                result(R.id.live_up, "…")
                hint(R.string.speed_testing_upload)
                val up = SpeedTest.upload()
                result(R.id.live_up, mbps(up))
                hint(R.string.speed_again)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                for (id in intArrayOf(R.id.live_down, R.id.live_up)) {
                    val view = findViewById<TextView>(id)
                    if (view.text == "…" || view.text.isEmpty()) view.text = "—"
                }
                hint(R.string.speed_failed)
            } finally {
                if (test === running) test = null
            }
        }
    }

    private fun clearResult() {
        test = null
        tested = null
        result(R.id.live_down, "—")
        result(R.id.live_up, "—")
        hint(R.string.speed_tap)
    }

    private fun result(id: Int, text: String) {
        findViewById<TextView>(id).text = text
    }

    private fun hint(text: Int) = findViewById<TextView>(R.id.live_hint).setText(text)

    private fun mbps(value: Double) = String.format(Locale.US, if (value < 10) "%.1f Mbps" else "%.0f Mbps", value)
}
