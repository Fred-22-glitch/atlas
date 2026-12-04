package com.alfredo.atlas.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSignatureMatcherTest {

    @Test
    fun avoidsFalsePositiveOnCommonRouterSubnetWithDifferentDnsOrGateway() {
        val home = NetworkFingerprint(
            ipv4Subnets = listOf("192.168.1.0/24"),
            gateways = listOf("192.168.1.1"),
            dnsServers = listOf("192.168.1.1", "1.1.1.1"),
            ipv6Prefixes = emptyList()
        )
        val coffeeShop = NetworkFingerprint(
            ipv4Subnets = listOf("192.168.1.0/24"),
            gateways = listOf("192.168.1.1"),
            dnsServers = listOf("8.8.8.8", "8.8.4.4"),
            ipv6Prefixes = emptyList()
        )

        assertFalse(NetworkSignatureMatcher.matches(home, coffeeShop))
        assertTrue(NetworkSignatureMatcher.matches(home, home.copy()))
    }

    @Test
    fun matchesCombinedIpv6PrefixAndIpv4Subnet() {
        val home = NetworkFingerprint(
            ipv4Subnets = listOf("192.168.2.0/24"),
            gateways = listOf("192.168.2.1"),
            dnsServers = listOf("192.168.2.1"),
            ipv6Prefixes = listOf("2804:14c:5b:1234::/64")
        )
        val homeLater = home.copy(dnsServers = listOf("1.1.1.1"))
        val otherWifi = home.copy(ipv6Prefixes = listOf("2804:14c:99:abcd::/64"), dnsServers = listOf("8.8.8.8"))

        assertTrue(NetworkSignatureMatcher.matches(home, homeLater))
        assertFalse(NetworkSignatureMatcher.matches(home, otherWifi))
    }

    @Test
    fun formatsIpv4SubnetsAndIgnoresLinkLocalIpv6() {
        val ipv4 = byteArrayOf(192.toByte(), 168.toByte(), 2, 112)
        assertEquals("192.168.2.0/24", NetworkSignatureMatcher.formatIpv4Subnet(ipv4, 24))

        val linkLocalV6 = ByteArray(16).apply {
            this[0] = 0xFE.toByte()
            this[1] = 0x80.toByte()
            this[15] = 0x01
        }
        assertNull(NetworkSignatureMatcher.formatIpv6Prefix64(linkLocalV6))

        val globalV6 = ByteArray(16).apply {
            this[0] = 0x28
            this[1] = 0x04
            this[2] = 0x01
            this[3] = 0x4C
            this[4] = 0x00
            this[5] = 0x5B
            this[6] = 0x12
            this[7] = 0x34
            this[15] = 0x09
        }
        assertEquals("2804:14c:5b:1234::/64", NetworkSignatureMatcher.formatIpv6Prefix64(globalV6))
    }

    @Test
    fun serializesAndDeserializesFingerprintCleanly() {
        val original = NetworkFingerprint(
            ipv4Subnets = listOf("192.168.2.0/24"),
            gateways = listOf("192.168.2.1"),
            dnsServers = listOf("192.168.2.1", "1.1.1.1"),
            ipv6Prefixes = listOf("2804:14c:5b:1234::/64")
        )
        val restored = NetworkFingerprint.deserialize(original.serialize())

        assertNotNull(restored)
        assertEquals(original.ipv4Subnets, restored?.ipv4Subnets)
        assertEquals(original.gateways, restored?.gateways)
        assertEquals(original.dnsServers.sorted(), restored?.dnsServers)
        assertEquals(original.ipv6Prefixes, restored?.ipv6Prefixes)
    }
}
