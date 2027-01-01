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
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Only a network bound to the selected SIM; never global/default network binding. */
@SuppressLint("MissingPermission")
internal object MailboxNetwork {
    fun <T> withClient(c: Context, account: PhoneAccountHandle, writeMode: Boolean = false, block: (BoundedImap) -> T): T {
        if (Build.VERSION.SDK_INT < 30) throw IOException("SIM-specific network unavailable")
        val credentials = MailboxEnrollment.approved(c, account) ?: throw IOException("Mailbox not approved")
        val approvedScope = MailboxEnrollment.scope(c, account) ?: throw IOException("Mailbox not approved")
        val tm = c.getSystemService(TelephonyManager::class.java) ?: throw IOException("SIM unavailable")
        val sub = tm.getSubscriptionId(account)
        if (!SubscriptionManager.isValidSubscriptionId(sub)) throw IOException("SIM unavailable")
        val manager = c.getSystemService(ConnectivityManager::class.java) ?: throw IOException("Network unavailable")
        val selected = AtomicReference<Network?>(null)
        val latch = CountDownLatch(1)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(TelephonyNetworkSpecifier.Builder().setSubscriptionId(sub).build()).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                selected.set(network); latch.countDown()
            }
            override fun onUnavailable() { latch.countDown() }
            override fun onLost(network: Network) { selected.compareAndSet(network, null) }
        }
        Diag.record(c, Event.MAILBOX_NETWORK_REQUESTED)
        try { manager.requestNetwork(request, callback, 12000) } catch (e: Throwable) {
            Diag.record(c, Event.MAILBOX_NETWORK_FAILED); throw e
        }
        try {
            if (!latch.await(13, TimeUnit.SECONDS)) throw IOException("Carrier data unavailable")
            val network = selected.get() ?: throw IOException("Carrier data unavailable")
            if (manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) != true)
                throw IOException("Wrong network")
            Diag.record(c, Event.MAILBOX_NETWORK_READY)
            var nextCheck = 0L
            var allowed = true
            fun stillAllowed(): Boolean {
                val now = System.nanoTime()
                if (now >= nextCheck) {
                    nextCheck = now + 250_000_000L
                    allowed = selected.get() == network && MailboxEnrollment.scope(c, account) == approvedScope &&
                        MailboxEnrollment.approved(c, account) == credentials
                    if (!allowed) Diag.record(c, Event.MAILBOX_NETWORK_REVOKED)
                }
                return allowed
            }
            if (!stillAllowed()) throw IOException("Mailbox no longer approved")
            Diag.record(c, if (credentials.port == 993) Event.MAILBOX_PORT_IMPLICIT_TLS else Event.MAILBOX_PORT_STARTTLS)
            Diag.record(c, Event.MAILBOX_DNS_ATTEMPTED)
            val addresses = try {
                network.getAllByName(credentials.host).filter {
                    !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isMulticastAddress
                }.distinct().take(3).ifEmpty { throw IOException("Carrier host unavailable") }
            } catch (e: Throwable) {
                Diag.record(c, Event.MAILBOX_DNS_FAILED); throw e
            }
            Diag.record(c, Event.MAILBOX_DNS_OK)
            var connected: Socket? = null
            // Only retry TCP failures, before any IMAP command or login. Each address is
            // resolved from the same explicitly approved hostname on the selected SIM.
            for (address in addresses) {
                if (!stillAllowed()) throw IOException("Mailbox no longer approved")
                val attempt = network.socketFactory.createSocket()
                Diag.record(c, Event.MAILBOX_TCP_ATTEMPTED)
                try {
                    attempt.connect(InetSocketAddress(address, credentials.port), 10_000)
                    connected = attempt
                    Diag.record(c, Event.MAILBOX_TCP_OK)
                    break
                } catch (e: IOException) {
                    runCatching { attempt.close() }
                    if (e is SocketTimeoutException) Diag.record(c, Event.MAILBOX_TCP_TIMEOUT)
                    Diag.record(c, Event.MAILBOX_TCP_FAILED)
                }
            }
            val socket = connected ?: throw IOException("Carrier connection unavailable")
            socket.use {
                return BoundedImap.connect(it, credentials, writeMode, { signal ->
                    Diag.record(c, when (signal) {
                        BoundedImap.Signal.GREETING_ATTEMPTED -> Event.MAILBOX_GREETING_ATTEMPTED
                        BoundedImap.Signal.GREETING_OK -> Event.MAILBOX_GREETING_OK
                        BoundedImap.Signal.GREETING_FAILED -> Event.MAILBOX_GREETING_FAILED
                        BoundedImap.Signal.CAPABILITY_ATTEMPTED -> Event.MAILBOX_CAPABILITY_ATTEMPTED
                        BoundedImap.Signal.CAPABILITY_OK -> Event.MAILBOX_CAPABILITY_OK
                        BoundedImap.Signal.CAPABILITY_FAILED -> Event.MAILBOX_CAPABILITY_FAILED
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
                }, ::stillAllowed).use(block)
            }
        } catch (e: Throwable) {
            Diag.record(c, Event.MAILBOX_NETWORK_FAILED)
            throw e
        } finally {
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
}
