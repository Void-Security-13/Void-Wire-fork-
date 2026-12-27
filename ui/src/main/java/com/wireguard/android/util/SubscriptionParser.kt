/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.util.Base64
import java.net.URLDecoder

/** Turns a 3x-ui subscription body (plain or base64) into wg-quick configs. */
object SubscriptionParser {
    data class Entry(val privateKey: String, val remark: String, val config: String)

    private const val SCHEME = "wireguard://"

    fun parse(body: String): List<Entry> = decodeBody(body).lineSequence()
        .map { it.trim() }
        .filter { it.startsWith(SCHEME) }
        .mapNotNull { parseLink(it) }
        .toList()

    private fun decodeBody(body: String): String {
        if (body.contains("://")) return body
        return try {
            String(Base64.decode(body.trim(), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            body
        }
    }

    // A literal "+" must survive in userinfo and fragment; in the query it means a space.
    private fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")

    private fun parseLink(link: String): Entry? = try {
        val rest = link.removePrefix(SCHEME)
        val beforeFragment = rest.substringBefore('#')
        val authority = beforeFragment.substringBefore('?').trimEnd('/')
        val params = beforeFragment.substringAfter('?', "").split('&')
            .filter { it.contains('=') }
            .associate { it.substringBefore('=').lowercase() to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val privateKey = clean(decode(authority.substringBeforeLast('@', "")))
        val endpoint = clean(authority.substringAfterLast('@'))
        val publicKey = clean(params["publickey"].orEmpty())
        val address = clean(params["address"].orEmpty())
        if (privateKey.isEmpty() || endpoint.isEmpty() || publicKey.isEmpty() || address.isEmpty()) {
            null
        } else {
            val config = buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = $privateKey")
                appendLine("Address = $address")
                appendLine("DNS = ${clean(params["dns"] ?: "1.1.1.1")}")
                appendLine("MTU = ${clean(params["mtu"] ?: "1280")}")
                appendLine("[Peer]")
                appendLine("PublicKey = $publicKey")
                params["presharedkey"]?.let { appendLine("PresharedKey = ${clean(it)}") }
                appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
                appendLine("Endpoint = $endpoint")
                appendLine("PersistentKeepalive = ${clean(params["keepalive"] ?: "25")}")
            }
            Entry(privateKey, decode(link.substringAfter('#', "")), config)
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    // Values come from the network: never let one start a new config line.
    private fun clean(value: String) = value.replace("\r", "").replace("\n", "").trim()
}
