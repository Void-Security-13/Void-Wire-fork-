/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.activity.MainActivity
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.launch

/** The bar at the top of the phone: start, stop and exit without opening the app. */
object VpnNotification {
    private const val TAG = "VoidWire/Notification"
    private const val CHANNEL = "control"
    private const val ID = 13
    const val ACTION_START = "com.voidwire.app.START"
    const val ACTION_STOP = "com.voidwire.app.STOP"
    const val ACTION_EXIT = "com.voidwire.app.EXIT"

    // Set by Exit, so switching the tunnels off does not bring the bar back.
    private var exited = false

    /** The app was opened again. */
    fun resume() {
        exited = false
        update()
    }

    fun update() {
        applicationScope.launch {
            try {
                show()
            } catch (e: Throwable) {
                Log.e(TAG, "Couldn't show the notification", e)
            }
        }
    }

    private suspend fun show() {
        val context = Application.get()
        val tunnels = Application.getTunnelManager().getTunnels()
        val running = tunnels.toList().firstOrNull { it.state == Tunnel.State.UP }
        if (running != null) exited = false
        if (exited || tunnels.isEmpty()) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.control_channel))
                .setShowBadge(false)
                .build()
        )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun button(action: String) = PendingIntent.getBroadcast(
            context, 0, Intent(context, ControlReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(context.getString(if (running != null) R.string.control_connected else R.string.control_disconnected))
            .setContentText(running?.name)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(0, context.getString(R.string.control_start), button(ACTION_START))
            .addAction(0, context.getString(R.string.control_stop), button(ACTION_STOP))
            .addAction(0, context.getString(R.string.control_exit), button(ACTION_EXIT))
            .build()
        try {
            manager.notify(ID, notification)
        } catch (e: SecurityException) {
            // Permission was taken away in the meantime.
        }
    }

    internal suspend fun run(context: Context, action: String) {
        val manager = Application.getTunnelManager()
        val tunnels = manager.getTunnels()
        val running = tunnels.toList().filter { it.state == Tunnel.State.UP }
        when (action) {
            ACTION_START -> if (running.isEmpty()) {
                val tunnel = SubscriptionManager.chosen()?.let { tunnels[it] } ?: manager.lastUsedTunnel
                    ?: tunnels.toList().firstOrNull() ?: return
                // Android's VPN consent can only be asked from inside the app.
                if (Application.getBackend() is GoBackend && android.net.VpnService.prepare(context) != null)
                    Toast.makeText(context, R.string.control_open_first, Toast.LENGTH_LONG).show()
                else
                    manager.setTunnelState(tunnel, Tunnel.State.UP)
            }

            ACTION_STOP -> for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.DOWN)

            ACTION_EXIT -> {
                exited = true
                for (tunnel in running) manager.setTunnelState(tunnel, Tunnel.State.DOWN)
                NotificationManagerCompat.from(context).cancel(ID)
                context.getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
            }
        }
    }
}

class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        val appContext = context.applicationContext
        applicationScope.launch {
            try {
                VpnNotification.run(appContext, action)
            } catch (e: Throwable) {
                Toast.makeText(appContext, ErrorMessages[e], Toast.LENGTH_LONG).show()
            } finally {
                pending.finish()
            }
        }
    }
}
