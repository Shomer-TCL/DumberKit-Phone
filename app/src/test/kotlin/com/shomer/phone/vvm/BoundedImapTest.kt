package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class BoundedImapTest {
    @Test fun noCredentialsIfStartTlsMissing() {
        val observed = AtomicReference<String?>()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val input = socket.getInputStream().bufferedReader()
                    val out = socket.getOutputStream()
                    out.write("* OK synthetic IMAP\r\n".toByteArray()); out.flush()
                    val first = input.readLine()
                    observed.set(first)
                    out.write("* CAPABILITY IMAP4rev1\r\nA1 OK capabilities\r\n".toByteArray()); out.flush()
                    try { input.readLine()?.let { observed.set(it) } } catch (_: SocketTimeoutException) {}
                }
            }
            val credentials = VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "test-secret")
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort), credentials) { true }
            }
            worker.join(5000)
            assertEquals("A1 CAPABILITY", observed.get())
        }
    }

    @Test fun rejectsHostBeforeAnyCommand() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val seen = AtomicReference<Int?>()
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    seen.set(socket.getInputStream().read())
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("evil.test", 143, "test", "secret")) { true }
            }
            worker.join(5000)
            assertEquals(-1, seen.get())
        }
    }
    @Test fun invalidGreetingIsDistinguishedAndNoCommandsSent() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val observed = AtomicReference<Int?>()
            val signals = mutableListOf<BoundedImap.Signal>()
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    socket.getOutputStream().write("* OKAY not valid\r\n".toByteArray())
                    socket.getOutputStream().flush()
                    observed.set(socket.getInputStream().read())
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "secret"),
                    diagnostic = { signals.add(it) }) { true }
            }
            worker.join(5000)
            assertEquals(-1, observed.get())
            assertEquals(listOf(BoundedImap.Signal.GREETING_ATTEMPTED, BoundedImap.Signal.GREETING_FAILED,
                BoundedImap.Signal.IMAP_FAILED), signals)
        }
    }

    @Test fun mixedCaseCapabilityAndDelayedGreetingProceedOnlyToStartTls() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val received = mutableListOf<String>()
            val signals = mutableListOf<BoundedImap.Signal>()
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val out = socket.getOutputStream()
                    val input = socket.getInputStream().bufferedReader()
                    Thread.sleep(5250)
                    out.write("* OK ready\r\n".toByteArray()); out.flush()
                    received.add(input.readLine())
                    out.write("* capability imap4rev1 starttls\r\nA1 OK capabilities\r\n".toByteArray()); out.flush()
                    received.add(input.readLine())
                    out.write("A2 NO TLS unavailable\r\n".toByteArray()); out.flush()
                    assertNull(input.readLine())
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "secret"),
                    diagnostic = { signals.add(it) }) { true }
            }
            worker.join(8000)
            assertEquals(listOf("A1 CAPABILITY", "A2 STARTTLS"), received)
            assertTrue(signals.containsAll(listOf(BoundedImap.Signal.GREETING_OK,
                BoundedImap.Signal.CAPABILITY_OK, BoundedImap.Signal.STARTTLS_ATTEMPTED, BoundedImap.Signal.STARTTLS_FAILED)))
            assertFalse(BoundedImap.Signal.AUTH_ATTEMPTED in signals)
        }
    }
}
