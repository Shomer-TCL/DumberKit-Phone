package com.shomer.phone.vvm

import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Local test CA fixture only; no custom trust path in production. Runner supplies synthetic PKCS12 trust store. */
class BoundedImapTlsFixtureTest {
    @Test fun trustedStartTlsMetadataAndAudioWithExactUid() {
        val path = System.getProperty("shomer.vvm.fixture.keystore")
        assumeTrue(path != null && File(path).isFile)
        val ks = KeyStore.getInstance("PKCS12").apply { File(path!!).inputStream().use { load(it, "synthetic-test".toCharArray()) } }
        val kms = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "synthetic-test".toCharArray())
        }
        val context = SSLContext.getInstance("TLS").apply { init(kms.keyManagers, null, null) }
        val failure = AtomicReference<Throwable?>()
        val voice = "#!AMR\n".toByteArray() + byteArrayOf(0, 1, 2)
        val encoded = java.util.Base64.getEncoder().encodeToString(voice)
        val header = "From: <+15551230000@fixture.test>\r\nDate: Thu, 31 Dec 2026 18:00:00 +0000\r\nContent-Duration: 5\r\n\r\n"
        val payload = "Content-Type: multipart/voice-message; boundary=voice\r\n\r\n--voice\r\nContent-Type: audio/amr\r\nContent-Transfer-Encoding: base64\r\n\r\n$encoded\r\n--voice--\r\n"
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val worker = thread {
                runCatching {
                    server.accept().use { plain ->
                        plain.soTimeout = 5000
                        fun read(socket: Socket): String = DataInputStream(socket.getInputStream()).let { input ->
                            val out = StringBuilder()
                            while (true) {
                                val b = input.readUnsignedByte()
                                if (b == 13) { check(input.readUnsignedByte() == 10); break }
                                out.append(b.toChar())
                            }
                            out.toString()
                        }
                        fun send(socket: Socket, s: String) {
                            socket.getOutputStream().write(s.toByteArray()); socket.getOutputStream().flush()
                        }
                        send(plain, "* OK synthetic IMAP\r\n")
                        check(read(plain) == "A1 CAPABILITY")
                        send(plain, "* CAPABILITY IMAP4rev1 STARTTLS\r\nA1 OK capabilities\r\n")
                        check(read(plain) == "A2 STARTTLS")
                        send(plain, "A2 OK begin TLS\r\n")
                        val tls = context.socketFactory.createSocket(plain, "fixture.imsvm.com", plain.port, false) as javax.net.ssl.SSLSocket
                        tls.use {
                            it.useClientMode = false; it.startHandshake()
                            check(read(it) == "A3 CAPABILITY")
                            send(it, "* CAPABILITY IMAP4rev1\r\nA3 OK capabilities\r\n")
                            check(read(it) == "A4 LOGIN \"fixture\" \"fixture-secret\"")
                            send(it, "A4 OK authenticated\r\n")
                            check(read(it) == "A5 EXAMINE INBOX")
                            send(it, "* OK [UIDVALIDITY 42] valid\r\nA5 OK [READ-ONLY] selected\r\n")
                            check(read(it) == "A6 UID SEARCH UNDELETED")
                            send(it, "* SEARCH 12\r\nA6 OK search\r\n")
                            check(read(it).startsWith("A7 UID FETCH 12 (UID FLAGS BODYSTRUCTURE BODY.PEEK[HEADER.FIELDS"))
                            send(it, "* 1 FETCH (UID 12 FLAGS () BODYSTRUCTURE ((\"AUDIO\" \"AMR\") \"VOICE-MESSAGE\") BODY[HEADER.FIELDS (FROM DATE CONTENT-DURATION CONTENT-TYPE)] {${header.toByteArray().size}}\r\n$header)\r\nA7 OK fetch\r\n")
                            check(read(it) == "A8 UID FETCH 12 (UID FLAGS BODY.PEEK[])")
                            send(it, "* 1 FETCH (UID 12 FLAGS () BODY[] {${payload.toByteArray().size}}\r\n$payload)\r\nA8 OK fetch\r\n")
                        }
                    }
                }.onFailure(failure::set)
            }
            BoundedImap.connect(Socket(InetAddress.getLoopbackAddress(), server.localPort),
                VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "fixture", "fixture-secret")) { true }.use { client ->
                val key = client.keys().single()
                assertEquals(VvmMailboxPolicy.MessageKey(42, 12), key)
                assertThrows(java.io.IOException::class.java) { client.fetch(VvmMailboxPolicy.MessageKey(41, 12)) }
                assertEquals("+15551230000", client.metadata(key)?.number)
                assertArrayEquals(voice, MailboxMime.audio(client.fetch(key).raw)?.bytes)
            }
            worker.join(10000)
            assertFalse(worker.isAlive)
            failure.get()?.let { throw AssertionError("Synthetic TLS server failed", it) }
        }
    }
    @Test fun wrongHostnameCertificateNeverSendsLogin() {
        val path = System.getProperty("shomer.vvm.fixture.keystore")
        assumeTrue(path != null && File(path).isFile)
        val ks = KeyStore.getInstance("PKCS12").apply { File(path!!).inputStream().use { load(it, "synthetic-test".toCharArray()) } }
        val kms = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "synthetic-test".toCharArray())
        }
        val context = SSLContext.getInstance("TLS").apply { init(kms.keyManagers, null, null) }
        val commandSeen = AtomicReference<Boolean>(false)
        (context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as javax.net.ssl.SSLServerSocket).use { server ->
            val worker = thread {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 4000
                        socket.getOutputStream().write("* OK synthetic\r\n".toByteArray())
                        socket.getOutputStream().flush()
                        commandSeen.set(socket.getInputStream().read() >= 0)
                    }
                }
            }
            assertThrows(java.io.IOException::class.java) {
                BoundedImap.connect(Socket(InetAddress.getLoopbackAddress(), server.localPort),
                    VvmMailboxPolicy.Credentials("different.imsvm.com", 993, "fixture", "fixture-secret")) { true }
            }
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertFalse(commandSeen.get())
        }
    }

}
