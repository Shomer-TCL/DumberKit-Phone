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
    @Test fun trustedStartTlsMetadataAndAudioWithExactUid() = exercise(false)
    @Test fun stockDigestMd5OverVerifiedStartTlsListsAndDownloads() = exercise(true)

    private fun exercise(digest: Boolean) {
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
                        check(read(plain) == "1 CAPABILITY")
                        send(plain, "* CAPABILITY IMAP4rev1 STARTTLS\r\n1 OK capabilities\r\n")
                        check(read(plain) == "2 STARTTLS")
                        send(plain, "2 OK begin TLS\r\n")
                        val tls = context.socketFactory.createSocket(plain, "fixture.imsvm.com", plain.port, false) as javax.net.ssl.SSLSocket
                        tls.use {
                            it.useClientMode = false; it.startHandshake()
                            check(read(it) == "3 CAPABILITY")
                            send(it, "* CAPABILITY IMAP4rev1" + (if (digest) " AUTH=DIGEST-MD5 LOGINDISABLED" else "") + "\r\n3 OK capabilities\r\n")
                            if (digest) {
                                check(read(it) == "4 AUTHENTICATE DIGEST-MD5")
                                fun b64(s: String) = java.util.Base64.getEncoder().encodeToString(s.toByteArray(Charsets.US_ASCII))
                                send(it, "+ " + b64("realm=\"fixture.test\",nonce=\"servernonce\",qop=\"auth\",algorithm=md5-sess,charset=utf-8") + "\r\n")
                                val reply = java.util.Base64.getDecoder().decode(read(it)).toString(Charsets.US_ASCII)
                                val cnonce = reply.substringAfter("cnonce=\"").substringBefore('"')
                                check(cnonce.isNotBlank() && !reply.contains("fixture-secret"))
                                fun md5(b: ByteArray) = java.security.MessageDigest.getInstance("MD5").digest(b)
                                fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 255) }
                                val a1 = hex(md5(md5("fixture:fixture.test:fixture-secret".toByteArray()) + ":servernonce:$cnonce".toByteArray()))
                                fun expected(method: String): String {
                                    val a2 = hex(md5("$method:imap/fixture.imsvm.com".toByteArray()))
                                    return hex(md5("$a1:servernonce:00000001:$cnonce:auth:$a2".toByteArray()))
                                }
                                check(reply.contains("response=${expected("AUTHENTICATE")}"))
                                send(it, "+ " + b64("rspauth=${expected("")}") + "\r\n")
                                check(read(it).isEmpty())
                            } else check(read(it) == "4 LOGIN \"fixture\" \"fixture-secret\"")
                            send(it, "4 OK authenticated\r\n")
                            check(read(it) == "5 EXAMINE INBOX")
                            send(it, "* OK [UIDVALIDITY 42] valid\r\n5 OK [READ-ONLY] selected\r\n")
                            check(read(it) == "6 UID SEARCH 1:* NOT DELETED")
                            send(it, "* SEARCH 12\r\n6 OK search\r\n")
                            check(read(it).startsWith("7 UID FETCH 12 (UID FLAGS INTERNALDATE RFC822.SIZE BODY.PEEK[HEADER.FIELDS"))
                            send(it, "* 1 FETCH (UID 12 FLAGS () INTERNALDATE \"31-Dec-2026 18:00:00 +0000\" RFC822.SIZE 300 BODY[HEADER.FIELDS (DATE SUBJECT FROM CONTENT-TYPE TO CC MESSAGE-ID CONTENT-DURATION)] {${header.toByteArray().size}}\r\n$header BODYSTRUCTURE ((AUDIO AMR) \"VOICE-MESSAGE\"))\r\n7 OK fetch\r\n")
                            check(read(it) == "8 UID FETCH 12 (UID FLAGS BODY.PEEK[])")
                            send(it, "* 1 FETCH (BODY[] {${payload.toByteArray().size}}\r\n$payload UID 12 FLAGS ())\r\n8 OK fetch\r\n")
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
