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
            val address = network.getAllByName(credentials.host).firstOrNull {
                !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isMulticastAddress
            } ?: throw IOException("Carrier host unavailable")
            val socket = network.socketFactory.createSocket()
            socket.use {
                it.connect(InetSocketAddress(address, credentials.port), 5000)
                return BoundedImap.connect(it, credentials, writeMode, { signal ->
                    Diag.record(c, when (signal) {
                        BoundedImap.Signal.TLS_ATTEMPTED -> Event.MAILBOX_TLS_ATTEMPTED
                        BoundedImap.Signal.TLS_OK -> Event.MAILBOX_TLS_OK
                        BoundedImap.Signal.TLS_REJECTED -> Event.MAILBOX_TLS_REJECTED
                        BoundedImap.Signal.AUTH_ATTEMPTED -> Event.MAILBOX_AUTH_ATTEMPTED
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
