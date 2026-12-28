/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.widget

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.wireguard.android.R
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.SubscriptionUi
import com.wireguard.android.util.applicationScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale

/** Remaining traffic and days of the chosen config. */
class SubscriptionCard(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private var job: Job? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        post {
            refresh()
            // Another subscription came on screen: don't wait for the next round to get its figures.
            if (key == "selected") applicationScope.launch { fetchUsage() }
        }
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.subscription_card, this, true)
        // Tapping the line under the ring adds a link when there are no figures to show.
        findViewById<View>(R.id.sub_used).setOnClickListener {
            val chosen = SubscriptionManager.chosen()
            if (SubscriptionManager.chosenWithoutSubscription()) SubscriptionUi.showAdd(context, chosen)
            else if (SubscriptionManager.current() == null) SubscriptionUi.showAdd(context, chosen)
        }
        // With several links, tapping the name moves to the next one.
        findViewById<View>(R.id.sub_name).setOnClickListener {
            SubscriptionManager.selectNext()
            refresh()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SubscriptionManager.observe(listener, true)
        refresh()
        // Redraw every second; ask the panel for fresh figures every 15 seconds while on screen.
        job = applicationScope.launch {
            var seconds = 0
            while (isActive) {
                if (windowVisibility == View.VISIBLE) {
                    if (seconds++ % 15 == 0) launch { fetchUsage() }
                    refresh()
                } else seconds = 0
                delay(1000)
            }
        }
    }

    private suspend fun fetchUsage() {
        try {
            SubscriptionManager.current()?.let { SubscriptionManager.refreshUsage(it.url) }
        } catch (e: IOException) {
            // Offline or server unreachable: keep the last figures.
        }
    }

    override fun onDetachedFromWindow() {
        job?.cancel()
        SubscriptionManager.observe(listener, false)
        super.onDetachedFromWindow()
    }

    private var shownUrl: String? = null

    // A short flash, so moving to another subscription is noticed.
    private fun flash() {
        animate().cancel()
        alpha = 0.15f
        scaleX = 0.93f
        scaleY = 0.93f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350).start()
    }

    private fun refresh() {
        val current = SubscriptionManager.current()
        if (current != null) {
            if (shownUrl != null && shownUrl != current.url) flash()
            shownUrl = current.url
        }
        val orphan = SubscriptionManager.chosenWithoutSubscription()
        val usage = if (orphan) null else current?.usage
        val all = SubscriptionManager.list()
        findViewById<TextView>(R.id.sub_name).apply {
            visibility = if (all.size > 1) View.VISIBLE else View.GONE
            if (current != null)
                text = "⇄ ${current.name}  (${all.indexOfFirst { it.url == current.url } + 1}/${all.size})"
        }
        val data = findViewById<TextView>(R.id.sub_data)
        val days = findViewById<TextView>(R.id.sub_days)
        val bar = findViewById<UsageRingView>(R.id.sub_ring)
        val consumed = findViewById<TextView>(R.id.sub_used)
        if (current == null || usage == null) {
            consumed.text = context.getString(
                if (current == null) R.string.subscription_tap_to_add
                else if (orphan) R.string.subscription_none_for_config
                else R.string.subscription_no_figures
            )
            data.text = "—"
            days.text = "—"
            bar.setFraction(0f)
            return
        }
        val used = SubscriptionManager.usedNow(current)
        var usedText = context.getString(R.string.subscription_used, formatBytes(used))
        if (usage.total > 0) usedText += " (${(used * 100 / usage.total).coerceAtMost(100)}%)"
        consumed.text = usedText
        if (usage.total <= 0) {
            data.setText(R.string.subscription_unlimited)
            bar.setFraction(1f)
        } else {
            data.text = formatBytes((usage.total - used).coerceAtLeast(0))
            // The ring starts full and empties as data is consumed.
            bar.setFraction(((usage.total - used).coerceAtLeast(0).toDouble() / usage.total).toFloat())
        }
        val seconds = usage.expire - System.currentTimeMillis() / 1000
        days.text = when {
            usage.expire <= 0 -> context.getString(R.string.subscription_unlimited)
            seconds <= 0 -> context.getString(R.string.subscription_expired)
            else -> ((seconds + 86399) / 86400).toString()
        }
    }

    // Binary units, the same as the panel shows.
    private fun formatBytes(bytes: Long): String {
        val gib = 1024.0 * 1024 * 1024
        return if (bytes >= gib) String.format(Locale.US, "%.2f GB", bytes / gib)
        else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
    }
}
