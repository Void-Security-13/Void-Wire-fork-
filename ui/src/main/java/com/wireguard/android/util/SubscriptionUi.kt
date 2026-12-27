/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.Activity
import android.content.Context
import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.R
import kotlinx.coroutines.launch

object SubscriptionUi {
    fun showDialog(context: Context) {
        val input = EditText(context).apply {
            setText(SubscriptionManager.url)
            hint = "https://"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val container = FrameLayout(context).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.subscription_title)
            .setView(container)
            .setPositiveButton(R.string.subscription_update) { _, _ ->
                SubscriptionManager.url = input.text.toString()
                if (SubscriptionManager.url.isNotEmpty())
                    update(context, manual = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun update(context: Context, manual: Boolean) {
        val appContext = context.applicationContext
        applicationScope.launch {
            val message = try {
                val count = SubscriptionManager.update(allowReconnect = manual)
                if (context is Activity && !context.isFinishing) UsageAlerts.requestPermission(context)
                UsageAlerts.check(appContext)
                context.getString(R.string.subscription_updated, count)
            } catch (e: Throwable) {
                Log.e("VoidWire/Subscription", "Update failed: ${e.javaClass.simpleName}")
                context.getString(R.string.subscription_failed, e.message ?: e.javaClass.simpleName)
            }
            if (manual)
                Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }
}
