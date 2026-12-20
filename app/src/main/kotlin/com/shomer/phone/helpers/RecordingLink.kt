package com.shomer.phone.helpers

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal object RecordingLink {
    private val taggedName = Regex("""[0-9]{8}_[0-9]{6}_\+?[0-9]{3,32}_r1([0-9a-f]{32})_[0-9a-f]{32}(?: \([0-9]+\))?\.m4a""")

    fun tagFromName(name: String): String? = taggedName.matchEntire(name)?.groupValues?.get(1)

    fun tag(key: ByteArray, started: Long, component: String?, account: String?, allowedNumber: String?): String? {
        val number = missedDestination(allowedNumber)?.takeIf { it.count(Char::isDigit) >= 3 } ?: return null
        if (started <= 0L || component.isNullOrBlank() || account.isNullOrBlank() || key.size != 32) return null
        if (component.length > 512 || account.length > 512) return null
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF("shomer-recording-call-v1")
            out.writeLong(started)
            out.writeUTF(component)
            out.writeUTF(account)
            out.writeUTF(number)
        }
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(bytes.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        }
    }
}

internal enum class RecordingSaveOutcome {
    SAVED, UNVERIFIED, DISCARDED;

    companion object {
        inline fun finish(discard: Boolean, stopped: Boolean, closed: Boolean, hasBytes: () -> Boolean,
            publish: () -> Boolean): RecordingSaveOutcome {
            if (discard) return DISCARDED
            if (!stopped || !closed || !hasBytes()) return UNVERIFIED
            return if (publish()) SAVED else UNVERIFIED
        }
    }
}
