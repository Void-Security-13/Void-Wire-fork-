/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.widget

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.net.toUri
import androidx.core.os.LocaleListCompat
import com.wireguard.android.R
import com.wireguard.android.util.SubscriptionManager
import com.wireguard.android.util.SubscriptionUi

/** Remaining traffic and days, with update and Telegram channel buttons. */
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
        val channel = context.getString(R.string.telegram_url)
        findViewById<View>(R.id.sub_telegram).apply {
            visibility = if (channel.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, channel.toUri()))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, channel, Toast.LENGTH_LONG).show()
                }
            }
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
        val bar = findViewById<ProgressBar>(R.id.sub_bar)
        findViewById<TextView>(R.id.sub_update).setText(
            if (SubscriptionManager.url.isEmpty()) R.string.subscription_add else R.string.subscription_refresh
        )
        if (usage == null) {
            data.text = "—"
            days.text = "—"
            bar.progress = 0
            return
        }
        if (usage.total <= 0) {
            data.setText(R.string.subscription_unlimited)
            bar.progress = 100
        } else {
            val left = (usage.total - usage.used).coerceAtLeast(0)
            data.text = Formatter.formatFileSize(context, left)
            bar.progress = (left.toDouble() / usage.total * 100).toInt()
        }
        val seconds = usage.expire - System.currentTimeMillis() / 1000
        days.text = when {
            usage.expire <= 0 -> context.getString(R.string.subscription_unlimited)
            seconds <= 0 -> context.getString(R.string.subscription_expired)
            else -> ((seconds + 86399) / 86400).toString()
        }
    }
}
