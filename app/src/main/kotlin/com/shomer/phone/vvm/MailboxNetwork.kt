package com.shomer.phone.vvm

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TelephonyNetworkSpecifier
import android.os.Build
import android.telecom.PhoneAccountHandle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.io.IOException
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import java.net.InetSocketAddress
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Only a network bound to the selected SIM; never global/default network binding. */
@SuppressLint("MissingPermission")
internal object MailboxNetwork {
    class Failure(val permanent: Boolean) : IOException("Carrier mailbox operation failed")

    fun <T> withClient(c: Context, account: PhoneAccountHandle, writeMode: Boolean = false,
                       cancel: MailboxCancel? = null, block: (BoundedImap) -> T): T {
        if (Build.VERSION.SDK_INT < 30) throw IOException("SIM-specific network unavailable")
        if (cancel?.active() == false) throw IOException("Mailbox operation canceled")
        val deadline = System.nanoTime() + BoundedImap.OPERATION_TIMEOUT_NS
        val session = MailboxEnrollment.approvedSession(c, account) ?: throw IOException("Mailbox not approved")
        val credentials = session.credentials
        val approvalGuard = MailboxEnrollment.approvalGuard(c, account, session)
        fun remainingMs(): Long {
            val value = (deadline - System.nanoTime()) / 1_000_000
            if (value <= 0) throw IOException("Mailbox operation expired")
            return value
        }
        val tm = c.getSystemService(TelephonyManager::class.java) ?: throw IOException("SIM unavailable")
        val sub = tm.getSubscriptionId(account)
        if (!SubscriptionManager.isValidSubscriptionId(sub)) throw IOException("SIM unavailable")
        val manager = c.getSystemService(ConnectivityManager::class.java) ?: throw IOException("Network unavailable")
        val selected = AtomicReference<Network?>(null)
        val activeSocket = AtomicReference<Socket?>(null)
        val latch = CountDownLatch(1)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(TelephonyNetworkSpecifier.Builder().setSubscriptionId(sub).build()).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                selected.set(network); latch.countDown()
            }
            override fun onUnavailable() { latch.countDown() }
            override fun onLost(network: Network) {
                if (selected.compareAndSet(network, null)) runCatching { activeSocket.get()?.close() }
            }
        }
        Diag.record(c, Event.MAILBOX_NETWORK_REQUESTED)
        try { manager.requestNetwork(request, callback, 12000) } catch (e: Throwable) {
            Diag.record(c, Event.MAILBOX_NETWORK_FAILED)
            runCatching { manager.unregisterNetworkCallback(callback) }
            throw IOException("Carrier network request failed")
        }
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        // Also bounds the rare blocked socket write/handshake; a timeout never enables retry.
        val watchdog = scheduler.schedule({ runCatching { activeSocket.get()?.close() } },
            (deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
        var permanentFailure = false
        var mailboxOpened = false
        try {
            val waiting = java.io.Closeable { latch.countDown() }
            cancel?.attach(waiting)
            try {
                if (!latch.await(minOf(13_000L, remainingMs()), TimeUnit.MILLISECONDS)) throw IOException("Carrier data unavailable")
            } finally { cancel?.detach(waiting) }
            if (cancel?.active() == false) throw IOException("Mailbox operation canceled")
            val network = selected.get() ?: throw IOException("Carrier data unavailable")
            if (manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) != true)
                throw IOException("Wrong network")
            Diag.record(c, Event.MAILBOX_NETWORK_READY)
            var nextCheck = 0L
            var allowed = true
            fun stillAllowed(): Boolean {
                val now = System.nanoTime()
                if (now >= deadline || cancel?.active() == false) return false
                if (allowed && (selected.get() != network || !approvalGuard())) {
                    allowed = false
                    Diag.record(c, Event.MAILBOX_NETWORK_REVOKED)
                }
                if (allowed && now >= nextCheck) {
                    nextCheck = now + 250_000_000L
                    allowed = selected.get() == network && MailboxEnrollment.approvedSession(c, account) == session
                    if (!allowed) Diag.record(c, Event.MAILBOX_NETWORK_REVOKED)
                }
                return allowed && System.nanoTime() < deadline && selected.get() == network
            }
            if (!stillAllowed()) throw IOException("Mailbox no longer approved")
            Diag.record(c, if (credentials.port == 993) Event.MAILBOX_PORT_IMPLICIT_TLS else Event.MAILBOX_PORT_STARTTLS)
            Diag.record(c, Event.MAILBOX_DNS_ATTEMPTED)
            val addresses = try {
                // Resolve once on the selected SIM. Bound the caller's DNS wait too; if
                // the platform resolver is still running after cancel, it cannot connect.
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val query = executor.submit<List<java.net.InetAddress>> {
                        network.getAllByName(credentials.host).toList()
                    }
                    val cancelDns = java.io.Closeable { query.cancel(true) }
                    cancel?.attach(cancelDns)
                    val values = try { query.get(minOf(12_000L, remainingMs()), TimeUnit.MILLISECONDS) }
                    catch (e: TimeoutException) { query.cancel(true); throw IOException("Carrier DNS timed out") }
                    finally { cancel?.detach(cancelDns) }
                    MailboxTransportRetry.addresses(values).ifEmpty { throw IOException("Carrier host unavailable") }
                } finally { executor.shutdownNow() }
            } catch (e: Throwable) {
                Diag.record(c, Event.MAILBOX_DNS_FAILED); throw e
            }
            Diag.record(c, Event.MAILBOX_DNS_OK)
            if (addresses.any { it is Inet4Address }) Diag.record(c, Event.MAILBOX_DNS_IPV4)
            if (addresses.any { it is Inet6Address }) Diag.record(c, Event.MAILBOX_DNS_IPV6)
            val client = MailboxTransportRetry.connect(addresses, deadline, ::stillAllowed, { signal ->
                Diag.record(c, when (signal) {
                    MailboxTransportRetry.Signal.ATTEMPT_IPV4 -> Event.MAILBOX_ATTEMPT_IPV4
                    MailboxTransportRetry.Signal.ATTEMPT_IPV6 -> Event.MAILBOX_ATTEMPT_IPV6
                    MailboxTransportRetry.Signal.RETRY_ADDRESS -> Event.MAILBOX_RETRY_ADDRESS
                    MailboxTransportRetry.Signal.RETRY_STARTTLS_FIRST -> Event.MAILBOX_RETRY_STARTTLS_FIRST
                    MailboxTransportRetry.Signal.DEADLINE -> Event.MAILBOX_OPERATION_DEADLINE
                })
            }) { address, startTlsFirst ->
                val attempt = try { network.socketFactory.createSocket() }
                catch (_: IOException) {
                    Diag.record(c, Event.MAILBOX_TCP_FAILED)
                    throw MailboxTransportRetry.TcpFailure()
                }
                activeSocket.set(attempt)
                cancel?.attach(attempt)
                Diag.record(c, Event.MAILBOX_TCP_ATTEMPTED)
                try {
                    if (!stillAllowed()) throw IOException("Mailbox no longer approved")
                    attempt.connect(InetSocketAddress(address, credentials.port), minOf(10_000L, remainingMs()).toInt())
                    Diag.record(c, Event.MAILBOX_TCP_OK)
                } catch (e: IOException) {
                    runCatching { attempt.close() }
                    if (e is SocketTimeoutException) Diag.record(c, Event.MAILBOX_TCP_TIMEOUT)
                    Diag.record(c, Event.MAILBOX_TCP_FAILED)
                    throw MailboxTransportRetry.TcpFailure()
                }
                BoundedImap.connect(attempt, credentials, writeMode, { signal ->
                    if (signal == BoundedImap.Signal.OPEN_OK) mailboxOpened = true
                    if (!mailboxOpened && signal in setOf(BoundedImap.Signal.TLS_REJECTED, BoundedImap.Signal.AUTH_REJECTED,
                            BoundedImap.Signal.IMAP_RESPONSE_BAD, BoundedImap.Signal.IMAP_RESPONSE_NO,
                            BoundedImap.Signal.IMAP_RESPONSE_INVALID, BoundedImap.Signal.IMAP_RESPONSE_WRONG_TAG,
                            BoundedImap.Signal.IMAP_CAPABILITY_EMPTY)) permanentFailure = true
                    Diag.record(c, when (signal) {
                        BoundedImap.Signal.GREETING_ATTEMPTED -> Event.MAILBOX_GREETING_ATTEMPTED
                        BoundedImap.Signal.GREETING_OK -> Event.MAILBOX_GREETING_OK
                        BoundedImap.Signal.GREETING_FAILED -> Event.MAILBOX_GREETING_FAILED
                        BoundedImap.Signal.CAPABILITY_ATTEMPTED -> Event.MAILBOX_CAPABILITY_ATTEMPTED
                        BoundedImap.Signal.CAPABILITY_OK -> Event.MAILBOX_CAPABILITY_OK
                        BoundedImap.Signal.CAPABILITY_FAILED -> Event.MAILBOX_CAPABILITY_FAILED
                        BoundedImap.Signal.GREETING_CAPABILITY -> Event.MAILBOX_GREETING_CAPABILITY
                        BoundedImap.Signal.GREETING_STARTTLS -> Event.MAILBOX_GREETING_STARTTLS
                        BoundedImap.Signal.GREETING_NO_CAPABILITY -> Event.MAILBOX_GREETING_NO_CAPABILITY
                        BoundedImap.Signal.GREETING_NO_STARTTLS -> Event.MAILBOX_GREETING_NO_STARTTLS
                        BoundedImap.Signal.STARTTLS_FIRST_RETRY -> Event.MAILBOX_STARTTLS_FIRST_RETRY
                        BoundedImap.Signal.SOCKET_WRITE_FAILED -> Event.MAILBOX_SOCKET_WRITE_FAILED
                        BoundedImap.Signal.SOCKET_FLUSH_FAILED -> Event.MAILBOX_SOCKET_FLUSH_FAILED
                        BoundedImap.Signal.SOCKET_READ_FAILED -> Event.MAILBOX_SOCKET_READ_FAILED
                        BoundedImap.Signal.SOCKET_TIMEOUT_SETUP_FAILED -> Event.MAILBOX_SOCKET_TIMEOUT_SETUP_FAILED
                        BoundedImap.Signal.SOCKET_RESET -> Event.MAILBOX_SOCKET_RESET
                        BoundedImap.Signal.SOCKET_PIPE -> Event.MAILBOX_SOCKET_PIPE
                        BoundedImap.Signal.SOCKET_CLOSED -> Event.MAILBOX_SOCKET_CLOSED
                        BoundedImap.Signal.SOCKET_OTHER -> Event.MAILBOX_SOCKET_OTHER
                        BoundedImap.Signal.GREETING_TO_SEND_LT_250MS -> Event.MAILBOX_GREETING_TO_SEND_LT_250MS
                        BoundedImap.Signal.GREETING_TO_SEND_LT_1000MS -> Event.MAILBOX_GREETING_TO_SEND_LT_1000MS
                        BoundedImap.Signal.GREETING_TO_SEND_GE_1000MS -> Event.MAILBOX_GREETING_TO_SEND_GE_1000MS
                        BoundedImap.Signal.STARTTLS_ATTEMPTED -> Event.MAILBOX_STARTTLS_ATTEMPTED
                        BoundedImap.Signal.STARTTLS_OK -> Event.MAILBOX_STARTTLS_OK
                        BoundedImap.Signal.STARTTLS_FAILED -> Event.MAILBOX_STARTTLS_FAILED
                        BoundedImap.Signal.READ_TIMEOUT -> Event.MAILBOX_READ_TIMEOUT
                        BoundedImap.Signal.IMAP_RESPONSE_NO -> Event.MAILBOX_IMAP_RESPONSE_NO
                        BoundedImap.Signal.IMAP_RESPONSE_BAD -> Event.MAILBOX_IMAP_RESPONSE_BAD
                        BoundedImap.Signal.IMAP_RESPONSE_BYE -> Event.MAILBOX_IMAP_RESPONSE_BYE
                        BoundedImap.Signal.IMAP_RESPONSE_EOF -> Event.MAILBOX_IMAP_RESPONSE_EOF
                        BoundedImap.Signal.IMAP_RESPONSE_INVALID -> Event.MAILBOX_IMAP_RESPONSE_INVALID
                        BoundedImap.Signal.IMAP_RESPONSE_WRONG_TAG -> Event.MAILBOX_IMAP_RESPONSE_WRONG_TAG
                        BoundedImap.Signal.IMAP_CAPABILITY_EMPTY -> Event.MAILBOX_IMAP_CAPABILITY_EMPTY
                        BoundedImap.Signal.IMAP_IO_ERROR -> Event.MAILBOX_IMAP_IO_ERROR
                        BoundedImap.Signal.TLS_ATTEMPTED -> Event.MAILBOX_TLS_ATTEMPTED
                        BoundedImap.Signal.TLS_OK -> Event.MAILBOX_TLS_OK
                        BoundedImap.Signal.TLS_REJECTED -> Event.MAILBOX_TLS_REJECTED
                        BoundedImap.Signal.AUTH_ATTEMPTED -> Event.MAILBOX_AUTH_ATTEMPTED
                        BoundedImap.Signal.AUTH_DIGEST_MD5 -> Event.MAILBOX_AUTH_DIGEST_MD5
                        BoundedImap.Signal.AUTH_LOGIN -> Event.MAILBOX_AUTH_LOGIN
                        BoundedImap.Signal.AUTH_OK -> Event.MAILBOX_AUTH_OK
                        BoundedImap.Signal.AUTH_REJECTED -> Event.MAILBOX_AUTH_REJECTED
                        BoundedImap.Signal.OPEN_OK -> Event.MAILBOX_OPEN_OK
                        BoundedImap.Signal.IMAP_FAILED -> Event.MAILBOX_IMAP_FAILED
                    })
                }, deadline, startTlsFirst, ::stillAllowed)
            }
            return client.use(block)
        } catch (e: Exception) {
            Diag.record(c, Event.MAILBOX_NETWORK_FAILED)
            throw Failure(permanentFailure)
        } finally {
            watchdog.cancel(false)
            scheduler.shutdownNow()
            activeSocket.getAndSet(null)?.let { socket ->
                cancel?.detach(socket)
                runCatching { socket.close() }
            }
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
}
