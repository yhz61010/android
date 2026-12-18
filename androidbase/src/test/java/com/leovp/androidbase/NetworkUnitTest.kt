package com.leovp.androidbase

import com.leovp.androidbase.utils.network.InternetUtil
import com.leovp.log.LLog
import com.leovp.log.LogContext
import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.robolectric.shadows.ShadowLog

class NetworkUnitTest {

    @BeforeEach
    fun setUp() {
        ShadowLog.stream = System.out
        LogContext.setLogImpl(LLog(tagPrefix = "LEO"))
    }

    @Test
    fun trimsHostAndPreservesAllAddressesInResolverOrder() {
        val v4 = InetAddress.getByName("192.0.2.1")
        val v6 = InetAddress.getByName("2001:db8::1")
        for (host in listOf("example.test", "example.test   ", "   example.test   ")) {
            val addresses = InternetUtil.resolveHost(host) { query ->
                assertEquals("example.test", query)
                arrayOf(v6, v4)
            }
            assertEquals(listOf(v6.hostAddress, v4.hostAddress), addresses)
        }
    }

    @Test
    fun failedLookupReturnsEmptyList() {
        val addresses = InternetUtil.resolveHost("missing.test") { throw UnknownHostException(it) }
        assertEquals(emptyList<String>(), addresses)
    }

    @Test
    fun resolvesNumericAddressesWithoutExternalDns() {
        for (host in listOf("203.107.43.165", "203.107.43.165   ", "   203.107.43.165   ")) {
            assertEquals(listOf("203.107.43.165"), InternetUtil.getIpsByHost(host))
        }
        assertEquals(listOf("0.0.48.57"), InternetUtil.getIpsByHost("12345"))
        assertEquals(emptyList<String>(), InternetUtil.getIpsByHost("https://example.test/abc"))
    }
}
