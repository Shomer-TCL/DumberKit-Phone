package com.shomer.phone.vvm

import java.io.IOException
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class MailboxTransportRetryTest {
    private val a = InetAddress.getByAddress(byteArrayOf(10, 1, 1, 1))
    private val b = InetAddress.getByAddress(byteArrayOf(10, 1, 1, 2))
    private val v6 = InetAddress.getByAddress(byteArrayOf(0x20, 1, 0x0d, 0x0b, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))
    private fun deadline() = System.nanoTime() + 10_000_000_000L

    @Test fun boundedMixedFamilyAlternationAndOneFallback() {
        val values = MailboxTransportRetry.addresses(listOf(InetAddress.getLoopbackAddress(), a, a, b, v6,
            InetAddress.getByAddress(byteArrayOf(10, 9, 9, 9))))
        assertEquals(listOf(a, v6, b), values)
        val seen = mutableListOf<Pair<InetAddress, Boolean>>()
        val events = mutableListOf<MailboxTransportRetry.Signal>()
        val result = MailboxTransportRetry.connect(values, deadline(), { true }, { events.add(it) }) { address, direct ->
            seen.add(address to direct)
            if (direct) "safe"
            else if (address == a) throw BoundedImap.OpenFailure(BoundedImap.Retry.CAPABILITY_TRANSPORT)
            else if (address == v6) throw BoundedImap.OpenFailure(BoundedImap.Retry.PRE_TLS_TRANSPORT)
            else throw MailboxTransportRetry.TcpFailure()
        }
        assertEquals("safe", result)
        assertEquals(listOf(a to false, v6 to false, b to false, a to true), seen)
        assertEquals(1, events.count { it == MailboxTransportRetry.Signal.RETRY_STARTTLS_FIRST })
        assertEquals(1, events.count { it == MailboxTransportRetry.Signal.ATTEMPT_IPV6 })
    }

    @Test fun neverRetryAfterProtocolRejectionTlsOrAuthentication() {
        val seen = mutableListOf<Pair<InetAddress, Boolean>>()
        assertThrows(BoundedImap.OpenFailure::class.java) {
            MailboxTransportRetry.connect(listOf(a, b, v6), deadline(), { true }) { address, direct ->
                seen.add(address to direct)
                if (address == a) throw BoundedImap.OpenFailure(BoundedImap.Retry.CAPABILITY_TRANSPORT)
                throw BoundedImap.OpenFailure(BoundedImap.Retry.NEVER)
            }
        }
        assertEquals(listOf(a to false, b to false), seen)
    }

    @Test fun neverRetryOnRevocationOrExpiredBudget() {
        var allowed = true
        var calls = 0
        assertThrows(IOException::class.java) {
            MailboxTransportRetry.connect(listOf(a), deadline(), { allowed }) { _, _ ->
                calls++
                allowed = false
                throw BoundedImap.OpenFailure(BoundedImap.Retry.CAPABILITY_TRANSPORT)
            }
        }
        assertEquals(1, calls)
        assertThrows(IOException::class.java) {
            MailboxTransportRetry.connect(listOf(a), System.nanoTime() - 1, { true }) { _, _ ->
                calls++
            }
        }
        assertEquals(1, calls)
    }

    @Test fun noStartTlsFallbackWithoutCapabilityTransportFailure() {
        var calls = 0
        assertThrows(IOException::class.java) {
            MailboxTransportRetry.connect(listOf(a, b), deadline(), { true }) { _, direct ->
                assertFalse(direct)
                calls++
                throw BoundedImap.OpenFailure(BoundedImap.Retry.PRE_TLS_TRANSPORT)
            }
        }
        assertEquals(2, calls)
    }
}
