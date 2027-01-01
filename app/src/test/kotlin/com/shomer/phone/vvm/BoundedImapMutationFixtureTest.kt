package com.shomer.phone.vvm

import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class BoundedImapMutationFixtureTest {
    private fun fixture(uidPlus: Boolean, test: (BoundedImap) -> Unit) {
        val path = System.getProperty("shomer.vvm.fixture.keystore")
        assumeTrue(path != null && File(path).isFile)
        val ks = KeyStore.getInstance("PKCS12").apply { File(path!!).inputStream().use { load(it, "synthetic-test".toCharArray()) } }
        val kms = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "synthetic-test".toCharArray())
        }
        val context = SSLContext.getInstance("TLS").apply { init(kms.keyManagers, null, null) }
        val error = AtomicReference<Throwable?>()
        val all = ArrayList<String>()
        (context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket).use { server ->
            val worker = thread {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 6000
                        val input = socket.getInputStream().bufferedReader()
                        val out = socket.getOutputStream()
                        fun send(s: String) { out.write(s.toByteArray()); out.flush() }
                        var seen = false
                        var deleted = false
                        var absent = false
                        send("* OK synthetic\r\n")
                        while (true) {
                            val line = input.readLine() ?: break
                            all.add(line)
                            val tag = line.substringBefore(' ')
                            val command = line.substringAfter(' ')
                            val response = when {
                                command == "CAPABILITY" -> "* CAPABILITY IMAP4rev1${if (uidPlus) " UIDPLUS" else ""}\r\n$tag OK caps\r\n"
                                command == "LOGIN \"fixture\" \"fixture-secret\"" -> "$tag OK login\r\n"
                                command == "SELECT INBOX" -> "* OK [UIDVALIDITY 42] valid\r\n$tag OK [READ-WRITE] selected\r\n"
                                command == "UID FETCH 12 (UID FLAGS)" -> {
                                    val flags = listOfNotNull("\\Seen".takeIf { seen }, "\\Deleted".takeIf { deleted }).joinToString(" ")
                                    (if (absent) "" else "* 1 FETCH (UID 12 FLAGS ($flags))\r\n") + "$tag OK fetch\r\n"
                                }
                                command == "UID STORE 12 +FLAGS.SILENT (\\Seen)" -> { seen = true; "$tag OK store\r\n" }
                                command == "UID STORE 12 -FLAGS.SILENT (\\Seen)" -> { seen = false; "$tag OK store\r\n" }
                                command == "UID STORE 12 +FLAGS.SILENT (\\Deleted)" && uidPlus -> { deleted = true; "$tag OK store\r\n" }
                                command == "UID EXPUNGE 12" && uidPlus && deleted -> { absent = true; "* 1 EXPUNGE\r\n$tag OK expunge\r\n" }
                                else -> throw AssertionError("Unexpected synthetic IMAP command")
                            }
                            send(response)
                        }
                        if (uidPlus) check(seen && deleted && absent)
                        else check(!deleted && !absent)
                    }
                }.onFailure(error::set)
            }
            BoundedImap.connect(Socket(InetAddress.getLoopbackAddress(), server.localPort),
                VvmMailboxPolicy.Credentials("fixture.imsvm.com", 993, "fixture", "fixture-secret"), true) { true }.use(test)
            worker.join(10000)
            assertFalse(worker.isAlive)
            error.get()?.let { throw AssertionError("Synthetic server failed", it) }
        }
        assertFalse(all.any { it.substringAfter(' ') == "EXPUNGE" || it.substringAfter(' ') == "CLOSE" })
    }

    @Test fun targetedReadAndDeleteWithUidPlus() = fixture(true) { client ->
        assertFalse(client.removeSelected(VvmMailboxPolicy.MessageKey(41, 12)))
        val exact = VvmMailboxPolicy.MessageKey(42, 12)
        assertTrue(client.markSeen(exact))
        assertTrue(client.removeSelected(exact))
    }

    @Test fun targetedReadThenUnreadWithValidatedTls() = fixture(false) { client ->
        val exact = VvmMailboxPolicy.MessageKey(42, 12)
        assertFalse(client.markUnseen(VvmMailboxPolicy.MessageKey(41, 12)))
        assertTrue(client.markSeen(exact))
        assertTrue(client.markUnseen(exact))
        assertTrue(client.markUnseen(exact)) // already unread; no unnecessary STORE
    }

    @Test fun noDeleteFlagWithoutUidPlus() = fixture(false) { client ->
        assertFalse(client.removeSelected(VvmMailboxPolicy.MessageKey(42, 12)))
    }
}
