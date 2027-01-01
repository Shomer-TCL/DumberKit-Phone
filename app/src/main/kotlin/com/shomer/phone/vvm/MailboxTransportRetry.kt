package com.shomer.phone.vvm

import java.io.IOException
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address

/** Bounded, same approved endpoint retry policy. No retry after STARTTLS or auth is attempted. */
internal object MailboxTransportRetry {
    const val MAX_ADDRESSES = 3
    enum class Signal { ATTEMPT_IPV4, ATTEMPT_IPV6, RETRY_ADDRESS, RETRY_STARTTLS_FIRST, DEADLINE }
    class TcpFailure : IOException("Carrier connection unavailable")

    fun addresses(values: List<InetAddress>): List<InetAddress> {
        val candidates = values.filter {
            !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isMulticastAddress &&
                (it is Inet4Address || it is Inet6Address)
        }.distinct()
        val first = candidates.firstOrNull() ?: return emptyList()
        // Preserve resolver's first preferred address, then alternate IP family when available.
        val alternate = candidates.firstOrNull { (it is Inet4Address) != (first is Inet4Address) }
        return (listOfNotNull(first, alternate) + candidates).distinct().take(MAX_ADDRESSES)
    }

    fun <T> connect(addresses: List<InetAddress>, deadlineNanos: Long, allowed: () -> Boolean,
                    diagnostic: (Signal) -> Unit = {},
                    attempt: (InetAddress, Boolean) -> T): T {
        require(addresses.size in 1..MAX_ADDRESSES && addresses.distinct().size == addresses.size)
        fun check() {
            if (System.nanoTime() >= deadlineNanos) {
                diagnostic(Signal.DEADLINE)
                throw IOException("Mailbox operation expired")
            }
            if (!allowed()) throw IOException("Mailbox no longer approved")
        }
        var fallback: InetAddress? = null
        fun record(address: InetAddress) = diagnostic(if (address is Inet4Address) Signal.ATTEMPT_IPV4 else Signal.ATTEMPT_IPV6)
        for ((index, address) in addresses.withIndex()) {
            check()
            if (index > 0) diagnostic(Signal.RETRY_ADDRESS)
            record(address)
            try { return attempt(address, false) }
            catch (_: TcpFailure) { /* no carrier protocol command issued */ }
            catch (e: BoundedImap.OpenFailure) {
                if (e.retry == BoundedImap.Retry.NEVER) throw e
                if (e.retry == BoundedImap.Retry.CAPABILITY_TRANSPORT) fallback = address
            }
        }
        // Exactly one additional pre-auth attempt with STARTTLS first, on an address that
        // actually greeted and then failed at CAPABILITY. No fallback after server rejection.
        fallback?.let { address ->
            check()
            diagnostic(Signal.RETRY_STARTTLS_FIRST)
            record(address)
            return attempt(address, true)
        }
        throw IOException("Carrier connection unavailable")
    }
}
