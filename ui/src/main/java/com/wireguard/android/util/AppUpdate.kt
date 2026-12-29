/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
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
    private const val RECHECK_MS = 10 * 60 * 1000L
    private var checkedAt = 0L
    private var offered = false
    private var link: String? = null

    /** True once a newer build has been seen; the main screen then shows its update button. */
    val available get() = link != null

    /** Set by the main screen to redraw that button. */
    var onAvailable: (() -> Unit)? = null

    fun showOffer(context: Context) {
        link?.let { offer(context, it) }
    }

    fun check(context: Context, manual: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!manual && (BuildConfig.DEBUG || (checkedAt != 0L && now - checkedAt < RECHECK_MS))) return
        checkedAt = now
        applicationScope.launch {
            try {
                val (code, link) = withContext(Dispatchers.IO) { latest() }
                if (code > BuildConfig.VERSION_CODE) {
                    this@AppUpdate.link = link
                    onAvailable?.invoke()
                    // The dialog opens by itself only once; after that the button is enough.
                    if (manual || !offered) offer(context, link)
                    offered = true
                } else if (manual) toast(context, R.string.app_update_none)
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
            val assets = release.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.first { it.getString("name").endsWith(".apk") }
            return code to apk.getString("browser_download_url")
        } finally {
            connection.disconnect()
        }
    }

    private fun offer(context: Context, link: String) {
        if ((context as? android.app.Activity)?.isFinishing != false) return
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.app_update_title)
            .setMessage(R.string.app_update_message)
            .setPositiveButton(R.string.app_update_download) { _, _ -> downloadAndInstall(context, link) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun downloadAndInstall(context: Context, link: String) {
        val density = context.resources.displayMetrics.density
        val bar = LinearProgressIndicator(context).apply { max = 100 }
        val percent = TextView(context).apply {
            gravity = Gravity.CENTER
            text = "0%"
        }
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(bar)
            addView(percent)
        }
        var job: Job? = null
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.app_update_downloading)
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ -> job?.cancel() }
            .show()
        val appContext = context.applicationContext
        job = applicationScope.launch {
            try {
                val file = File(appContext.cacheDir, "update.apk")
                download(link, file) { value ->
                    bar.setProgressCompat(value, true)
                    percent.text = "$value%"
                }
                withContext(Dispatchers.IO) { install(appContext, file) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("VoidWire/AppUpdate", "Install failed: ${e.javaClass.simpleName}")
                toast(appContext, R.string.app_update_failed)
            } finally {
                if (dialog.isShowing && !(context as android.app.Activity).isDestroyed) dialog.dismiss()
            }
        }
    }

    private suspend fun download(link: String, file: File, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val connection = URL(link).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.contentLength
            var done = 0L
            var shown = -1
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(32768)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        val value = if (total > 0) (done * 100 / total).toInt() else 0
                        if (value != shown) {
                            shown = value
                            withContext(Dispatchers.Main) { progress(value) }
                        }
                    }
                }
            }
            if (total > 0 && done != total.toLong()) throw IOException("Download cut short")
        } finally {
            connection.disconnect()
        }
    }

    // Android itself refuses a package that is not signed with the installed app's key.
    private fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("apk", 0, file.length()).use { output ->
                file.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val status = PendingIntent.getBroadcast(context, id, Intent(context, InstallReceiver::class.java), flags)
            session.commit(status.intentSender)
        }
        file.delete()
    }

    private fun toast(context: Context, text: Int) =
        Toast.makeText(context.applicationContext, context.getString(text), Toast.LENGTH_LONG).show()
}

/** Shows Android's install confirmation when it asks for one. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }

            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Toast.makeText(context, R.string.app_update_failed, Toast.LENGTH_LONG).show()
        }
    }
}
