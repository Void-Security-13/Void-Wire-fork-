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
    /** Lists the saved links; tapping one offers to show or remove it. */
    fun showDialog(context: Context) {
        val all = SubscriptionManager.list()
        if (all.isEmpty()) {
            showAdd(context)
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.subscription_title)
            .setItems(all.map { it.name }.toTypedArray()) { _, index -> showOne(context, all[index]) }
            .setPositiveButton(R.string.subscription_add) { _, _ -> showAdd(context) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showOne(context: Context, subscription: SubscriptionManager.Subscription) {
        MaterialAlertDialogBuilder(context)
            .setTitle(subscription.name)
            .setPositiveButton(R.string.subscription_show) { _, _ -> SubscriptionManager.select(subscription.url) }
            .setNeutralButton(R.string.subscription_remove) { _, _ ->
                applicationScope.launch {
                    try {
                        SubscriptionManager.remove(subscription.url)
                    } catch (e: Throwable) {
                        Toast.makeText(context.applicationContext, ErrorMessages[e], Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAdd(context: Context) {
        val input = EditText(context).apply {
            hint = "https://"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val container = FrameLayout(context).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.subscription_add)
            .setView(container)
            .setPositiveButton(R.string.subscription_update) { _, _ ->
                try {
                    update(context, manual = true, only = SubscriptionManager.add(input.text.toString()))
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun update(context: Context, manual: Boolean, only: String? = null) {
        val appContext = context.applicationContext
        applicationScope.launch {
            val message = try {
                val count = SubscriptionManager.update(allowReconnect = manual, only = only)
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
