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
                    out.write("* CAPABILITY IMAP4rev1\r\n1 OK capabilities\r\n".toByteArray()); out.flush()
                    try { input.readLine()?.let { observed.set(it) } } catch (_: SocketTimeoutException) {}
                }
            }
            val credentials = VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "test-secret")
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort), credentials) { true }
            }
            worker.join(5000)
            assertEquals("1 CAPABILITY", observed.get())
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
                    out.write("* capability imap4rev1 starttls\r\n1 OK capabilities\r\n".toByteArray()); out.flush()
                    received.add(input.readLine())
                    out.write("2 NO TLS unavailable\r\n".toByteArray()); out.flush()
                    assertNull(input.readLine())
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "secret"),
                    diagnostic = { signals.add(it) }) { true }
            }
            worker.join(8000)
            assertEquals(listOf("1 CAPABILITY", "2 STARTTLS"), received)
            assertTrue(signals.containsAll(listOf(BoundedImap.Signal.GREETING_OK,
                BoundedImap.Signal.CAPABILITY_OK, BoundedImap.Signal.STARTTLS_ATTEMPTED, BoundedImap.Signal.STARTTLS_FAILED)))
            assertFalse(BoundedImap.Signal.AUTH_ATTEMPTED in signals)
        }
    }

    @Test fun stockDecimalTagsAndTaggedCapabilities() {
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val received = mutableListOf<String>()
            val signals = mutableListOf<BoundedImap.Signal>()
            val worker = thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val out = socket.getOutputStream()
                    val input = socket.getInputStream().bufferedReader()
                    out.write("* OK ready\r\n".toByteArray()); out.flush()
                    received.add(input.readLine())
                    out.write("1 OK [CAPABILITY IMAP4rev1 STARTTLS] ready\r\n".toByteArray()); out.flush()
                    received.add(input.readLine())
                    out.write("2 BAD unavailable\r\n".toByteArray()); out.flush()
                    assertNull(input.readLine())
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "secret"),
                    diagnostic = { signals.add(it) }) { true }
            }
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertEquals(listOf("1 CAPABILITY", "2 STARTTLS"), received)
            assertTrue(signals.contains(BoundedImap.Signal.CAPABILITY_OK))
            assertTrue(signals.contains(BoundedImap.Signal.IMAP_RESPONSE_BAD))
            assertFalse(BoundedImap.Signal.AUTH_ATTEMPTED in signals)
        }
    }

    @Test fun capabilityFailuresAreRedactedAndNeverSendCredentials() {
        val cases = listOf(
            "1 NO sensitive arbitrary text\r\n" to BoundedImap.Signal.IMAP_RESPONSE_NO,
            "1 BAD sensitive arbitrary text\r\n" to BoundedImap.Signal.IMAP_RESPONSE_BAD,
            "* BYE sensitive arbitrary text\r\n" to BoundedImap.Signal.IMAP_RESPONSE_BYE,
            "1 OK nothing\r\n" to BoundedImap.Signal.IMAP_CAPABILITY_EMPTY,
            "A1 OK stale tag\r\n" to BoundedImap.Signal.IMAP_RESPONSE_WRONG_TAG,
            "* CAPABILITY IMAP4rev1\n" to BoundedImap.Signal.IMAP_RESPONSE_INVALID,
            "" to BoundedImap.Signal.IMAP_RESPONSE_EOF
        )
        cases.forEach { (response, expected) ->
            ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
                val observed = mutableListOf<String>()
                val signals = mutableListOf<BoundedImap.Signal>()
                val worker = thread {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader()
                        val out = socket.getOutputStream()
                        out.write("* OK ready\r\n".toByteArray()); out.flush()
                        observed.add(input.readLine())
                        out.write(response.toByteArray()); out.flush()
                        socket.shutdownOutput()
                        input.readLine()?.let { observed.add(it) }
                    }
                }
                val failure = assertThrows(BoundedImap.OpenFailure::class.java) {
                    BoundedImap.connect(Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort),
                        VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "test", "secret"),
                        diagnostic = { signals.add(it) }) { true }
                }
                worker.join(5000)
                assertFalse(worker.isAlive)
                assertEquals(listOf("1 CAPABILITY"), observed)
                assertTrue(signals.contains(expected))
                assertEquals(if (expected == BoundedImap.Signal.IMAP_RESPONSE_EOF) BoundedImap.Retry.CAPABILITY_TRANSPORT
                    else BoundedImap.Retry.NEVER, failure.retry)
                assertNull(failure.cause)
                assertFalse(failure.message.orEmpty().contains("sensitive"))
                assertTrue(signals.contains(BoundedImap.Signal.CAPABILITY_FAILED))
                assertFalse(BoundedImap.Signal.AUTH_ATTEMPTED in signals)
            }
        }
    }
}
