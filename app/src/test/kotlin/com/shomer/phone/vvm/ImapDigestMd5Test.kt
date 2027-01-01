package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ImapDigestMd5Test {
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.US_ASCII))
    private val creds = VvmMailboxPolicy.Credentials("fixture.imsvm.com", 143, "chris", "secret")
    @Test fun independentDigestKnownVectorAndServerProof() {
        val challenge = b64("realm=\"fixture.test\",nonce=\"servernonce\",qop=\"auth,auth-int\",algorithm=md5-sess,charset=utf-8")
        val reply = ImapDigestMd5.respond(challenge, creds, "clientnonce")
        val decoded = Base64.getDecoder().decode(reply.encoded).toString(Charsets.US_ASCII)
        assertTrue(decoded.contains("digest-uri=\"imap/fixture.imsvm.com\""))
        assertTrue(decoded.contains("response=ca22573ac78e310af09a110fb8ce2a3c"))
        assertTrue(reply.serverVerified(b64("rspauth=131c9227dd0d90a3ec0181e4715b09e0")))
        assertFalse(reply.serverVerified(b64("rspauth=" + "0".repeat(32))))
        assertFalse(reply.serverVerified(b64("rspauth=131c9227dd0d90a3ec0181e4715b09e0,extra=1")))
        assertFalse(decoded.contains("secret"))
    }
    @Test fun rejectsUnsafeChallengesAndMalformedContinuation() {
        for (bad in listOf("nonce=n,algorithm=md5-sess,qop=auth-conf", "nonce=n,nonce=m,algorithm=md5-sess",
            "realm=\"broken,nonce=n,algorithm=md5-sess", "nonce=n,algorithm=md5", "nonce=n,algorithm=md5-sess,charset=bogus")) {
            assertThrows(java.io.IOException::class.java) { ImapDigestMd5.respond(b64(bad), creds, "clientnonce") }
        }
    }
}
