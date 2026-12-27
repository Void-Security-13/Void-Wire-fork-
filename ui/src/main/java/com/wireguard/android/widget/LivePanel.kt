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
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.applicationScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/** Connection state, duration and live speed of the running tunnel. */
class LivePanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private var job: Job? = null
    private var last: Sample? = null

    private data class Sample(val name: String, val rx: Long, val tx: Long, val at: Long)

    init {
        LayoutInflater.from(context).inflate(R.layout.live_panel, this, true)
        show(R.string.live_disconnected, R.color.live_off, 0, 0, "")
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
        super.onDetachedFromWindow()
    }

    private suspend fun tick() {
        try {
            val manager = Application.getTunnelManager()
            val tunnel: ObservableTunnel? = manager.getTunnels().firstOrNull { it.state == Tunnel.State.UP }
            if (tunnel == null) {
                last = null
                SubscriptionManager.setActiveTunnel(null)
                show(R.string.live_disconnected, R.color.live_off, 0, 0, "")
                return
            }
            SubscriptionManager.setActiveTunnel(tunnel.name)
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

    private fun speed(bytes: Long) =
        if (bytes >= 1024 * 1024) String.format(Locale.US, "%.1f MB/s", bytes / (1024.0 * 1024))
        else String.format(Locale.US, "%.0f KB/s", bytes / 1024.0)
}
