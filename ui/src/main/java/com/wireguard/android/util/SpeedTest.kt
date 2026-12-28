/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Measures the throughput of the current connection in Mbit/s, using Cloudflare's speed test endpoints. */
object SpeedTest {
    private const val DOWN_BYTES = 10_000_000
    private const val UP_BYTES = 4_000_000
    private const val LIMIT_MS = 8_000L

    suspend fun download(): Double = withContext(Dispatchers.IO) {
        val connection = open("https://speed.cloudflare.com/__down?bytes=$DOWN_BYTES")
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            val start = SystemClock.elapsedRealtime()
            connection.inputStream.use { input ->
                while (SystemClock.elapsedRealtime() - start < LIMIT_MS) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                }
            }
            rate(total, SystemClock.elapsedRealtime() - start)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun upload(): Double = withContext(Dispatchers.IO) {
        val connection = open("https://speed.cloudflare.com/__up")
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setChunkedStreamingMode(16 * 1024)
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            val start = SystemClock.elapsedRealtime()
            connection.outputStream.use { output ->
                while (total < UP_BYTES && SystemClock.elapsedRealtime() - start < LIMIT_MS) {
                    ensureActive()
                    output.write(buffer)
                    total += buffer.size
                }
            }
            // The answer arrives only after the server has received everything.
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            rate(total, SystemClock.elapsedRealtime() - start)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 10_000
        useCaches = false
        setRequestProperty("Accept-Encoding", "identity")
    }

    private fun rate(bytes: Long, millis: Long): Double {
        if (bytes == 0L) throw IOException("No data")
        return bytes * 8.0 / millis.coerceAtLeast(1) / 1000
    }
}
