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
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.wireguard.android.R
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.SubscriptionUi
import java.util.Locale

/** Remaining traffic and days, with the update and language buttons. */
class SubscriptionCard(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> post { refresh() } }

    init {
        LayoutInflater.from(context).inflate(R.layout.subscription_card, this, true)
        findViewById<View>(R.id.sub_update).setOnClickListener {
            if (SubscriptionManager.url.isEmpty()) SubscriptionUi.showDialog(context)
            else SubscriptionUi.update(context, manual = true)
        }
        findViewById<View>(R.id.sub_language).setOnClickListener {
            val persian = resources.configuration.locales[0].language == "fa"
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(if (persian) "en" else "fa-IR"))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SubscriptionManager.observe(listener, true)
        refresh()
    }

    override fun onDetachedFromWindow() {
        SubscriptionManager.observe(listener, false)
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        val usage = SubscriptionManager.usage
        val data = findViewById<TextView>(R.id.sub_data)
        val days = findViewById<TextView>(R.id.sub_days)
        val bar = findViewById<UsageRingView>(R.id.sub_ring)
        findViewById<TextView>(R.id.sub_update).setText(
            if (SubscriptionManager.url.isEmpty()) R.string.subscription_add else R.string.subscription_refresh
        )
        if (usage == null) {
            data.text = "—"
            days.text = "—"
            bar.setFraction(0f)
            return
        }
        if (usage.total <= 0) {
            data.setText(R.string.subscription_unlimited)
            bar.setFraction(1f)
        } else {
            val left = (usage.total - usage.used).coerceAtLeast(0)
            data.text = formatBytes(left)
            bar.setFraction((left.toDouble() / usage.total).toFloat())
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
