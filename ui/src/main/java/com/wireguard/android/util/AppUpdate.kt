/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.BuildConfig
import com.wireguard.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Looks for a newer build on GitHub Releases and offers to download it. */
object AppUpdate {
    private const val LATEST = "https://api.github.com/repos/Void-Security-13/Void-Wire-fork-/releases/latest"
    private var checked = false

    fun check(context: Context, manual: Boolean) {
        if (!manual && (checked || BuildConfig.DEBUG)) return
        checked = true
        applicationScope.launch {
            try {
                val (code, link) = withContext(Dispatchers.IO) { latest() }
                if (code > BuildConfig.VERSION_CODE) offer(context, link)
                else if (manual) toast(context, R.string.app_update_none)
            } catch (e: Throwable) {
                Log.e("VoidWire/AppUpdate", "Check failed: ${e.javaClass.simpleName}")
                if (manual) toast(context, R.string.app_update_failed)
            }
        }
    }

    // Releases are tagged "build-<versionCode>".
    private fun latest(): Pair<Int, String> {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            val release = JSONObject(connection.inputStream.bufferedReader().readText())
            val code = release.getString("tag_name").removePrefix("build-").toInt()
            return code to release.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
        } finally {
            connection.disconnect()
        }
    }

    private fun offer(context: Context, link: String) {
        if ((context as? android.app.Activity)?.isFinishing != false) return
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.app_update_title)
            .setMessage(R.string.app_update_message)
            .setPositiveButton(R.string.app_update_download) { _, _ ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, link, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(context: Context, text: Int) =
        Toast.makeText(context.applicationContext, context.getString(text), Toast.LENGTH_LONG).show()
}
