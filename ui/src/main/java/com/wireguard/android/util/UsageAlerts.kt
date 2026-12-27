/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.wireguard.android.R
import com.wireguard.android.activity.MainActivity
import java.util.concurrent.TimeUnit

/** Warns once when data or days are running out, and again when it gets worse. */
object UsageAlerts {
    private const val CHANNEL = "usage"
    private const val GIB = 1024L * 1024 * 1024
    private var asked = false

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UsageWorker>(6, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("usage", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun requestPermission(activity: Activity) {
        if (asked || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        asked = true
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    fun check(context: Context) {
        val all = SubscriptionManager.list()
        for (subscription in all)
            checkOne(context, subscription, if (all.size > 1) subscription.name + ": " else "")
    }

    private fun checkOne(context: Context, subscription: SubscriptionManager.Subscription, prefix: String) {
        val usage = subscription.usage ?: return
        val messages = ArrayList<Int>()
        val levels = StringBuilder()
        if (usage.total > 0) {
            val left = usage.total - usage.used
            if (left <= 0) {
                messages.add(R.string.alert_data_finished)
                levels.append("D0")
            } else if (left <= minOf(GIB, usage.total / 10)) {
                messages.add(R.string.alert_data_low)
                levels.append("D1")
            }
        }
        if (usage.expire > 0) {
            val seconds = usage.expire - System.currentTimeMillis() / 1000
            if (seconds <= 0) {
                messages.add(R.string.alert_time_finished)
                levels.append("T0")
            } else if (seconds <= 3 * 86400) {
                messages.add(R.string.alert_time_low)
                levels.append("T1")
            }
        }
        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val level = levels.toString()
        if (level == prefs.getString(subscription.url, "")) return
        val manager = NotificationManagerCompat.from(context)
        if (messages.isNotEmpty()) {
            // Left unrecorded, so it is shown once notifications are allowed.
            if (!manager.areNotificationsEnabled()) return
            post(context, manager, subscription.url.hashCode(), prefix + messages.joinToString("\n") { context.getString(it) })
        }
        prefs.edit().putString(subscription.url, level).apply()
    }

    private fun post(context: Context, manager: NotificationManagerCompat, id: Int, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.alert_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Permission was withdrawn between the check and the post.
        }
    }
}

class UsageWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        for (subscription in SubscriptionManager.list())
            SubscriptionManager.refreshUsage(subscription.url)
        Result.success()
    } catch (e: java.io.IOException) {
        Result.retry()
    }
}
