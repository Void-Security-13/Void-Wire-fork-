/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.os.SystemClock
import android.util.Log
import com.wireguard.android.Application
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Watches the running tunnel. When data goes out and nothing comes back, the tunnel moves to a
 * new port while the VPN stays up, so that a game does not lose its connection.
 */
object AutoReconnect {
    private const val TAG = "VoidWire/AutoReconnect"
    private const val SENT_BYTES = 400

    fun start() {
        applicationScope.launch {
            var name: String? = null
            var rx = 0L
            var tx = 0L
            var silentSince = 0L
            var tries = 0
            while (true) {
                delay(1000)
                try {
                    val manager = Application.getTunnelManager()
                    val backend = Application.getBackend() as? GoBackend ?: return@launch
                    val tunnel = manager.getTunnels().firstOrNull { it.state == Tunnel.State.UP }
                    if (tunnel == null) {
                        name = null
                        continue
                    }
                    val statistics = manager.getTunnelStatistics(tunnel)
                    val now = SystemClock.elapsedRealtime()
                    // Something came in, or this is another or a restarted tunnel.
                    if (tunnel.name != name || statistics.totalRx() != rx || statistics.totalTx() < tx) {
                        name = tunnel.name
                        rx = statistics.totalRx()
                        tx = statistics.totalTx()
                        silentSince = 0
                        tries = 0
                        continue
                    }
                    if (statistics.totalTx() == tx) continue
                    if (silentSince == 0L) silentSince = now
                    // Soon at first; less often when the server or the internet is really gone.
                    val patience = if (tries == 0) 6_000 else if (tries < 5) 10_000 else 30_000
                    if (now - silentSince >= patience && statistics.totalTx() - tx >= SENT_BYTES) {
                        Log.i(TAG, "No answer, moving to a new port")
                        withContext(Dispatchers.IO) { backend.rebind(tunnel) }
                        tries++
                        tx = statistics.totalTx()
                        silentSince = 0
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Check failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
