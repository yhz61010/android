@file:Suppress("unused")

package com.leovp.androidbase.utils.network

import com.leovp.log.LogContext
import java.net.InetAddress
import kotlin.concurrent.thread

/**
 * Author: Michael Leo
 * Date: 20-6-18 下午2:51
 */
object InternetUtil {
    private const val TAG = "InternetUtil"

    fun getIpsByHost(host: String): List<String> = resolveHost(host, InetAddress::getAllByName)

    internal fun resolveHost(host: String, lookup: (String) -> Array<InetAddress>): List<String> =
        try {
            lookup(host.trim()).mapNotNull { it.hostAddress }
        } catch (e: Exception) {
            LogContext.log.e(TAG, "getIpsByName error host=$host. Exception: $e")
            emptyList()
        }

    fun getIpsByHost(host: String, callback: (List<String>) -> Unit) {
        thread { callback(getIpsByHost(host)) }
    }
}
