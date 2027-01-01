package com.shomer.phone.helpers

/** Local-only carrier voicemail indicator, not a visual voicemail mailbox client.
 * TCL stock vvm_config.xml (blob e8e9bfba90a6837fc301a2b3983e443dd335d8a1);
 * stock LegacyModeSmsHandler and SyncMessage use SYNC(ev=NM/MBU,c) and MBOXUPDATE(m).
 */
internal object LegacyVvmPolicy {
    private val stockVvm3 = setOf("310004", "310010", "310012", "310013", "310890", "310910",
        "311110", "311390", "311480", "311481", "311482", "311483", "311484", "311485",
        "311486", "311487", "311488", "311489") + (311270..311289).map(Int::toString)
    // 310590 occurs in the earlier CVVM profile as well: avoid the ambiguous stock fallback.
    private val protocols = setOf("vvm_type_vvm3", "vvm_type_omtp", "vvm_type_cvvm")

    fun prefix(protocol: String?, legacy: Boolean, prefix: String?, operator: String?): String? {
        if (!protocol.isNullOrBlank()) {
            if (protocol !in protocols || !legacy) return null
            return when {
                protocol == "vvm_type_vvm3" && (prefix.isNullOrBlank() || prefix == "//VVM") -> "//VZWVVM"
                prefix.isNullOrBlank() -> "//VVM"
                prefix.length in 5..32 && prefix.startsWith("//") && prefix.drop(2).all { it in 'A'..'Z' || it in '0'..'9' } -> prefix
                else -> null
            }
        }
        return if (operator in stockVvm3) "//VZWVVM" else null
    }

    /** Only named categories; never expose actual prefix, trigger, count, or message body. */
    enum class Grammar { SYNC_NM, SYNC_MBU, SYNC_OTHER, MBOXUPDATE, STATUS, UNRECOGNIZED, OTHER, MISSING }
    fun grammar(event: String?, trigger: String?): Grammar = when (event) {
        "SYNC" -> when (trigger) {
            "NM" -> Grammar.SYNC_NM
            "MBU" -> Grammar.SYNC_MBU
            else -> Grammar.SYNC_OTHER
        }
        "MBOXUPDATE" -> Grammar.MBOXUPDATE
        "STATUS" -> Grammar.STATUS
        "UNRECOGNIZED" -> Grammar.UNRECOGNIZED
        null, "" -> Grammar.MISSING
        else -> Grammar.OTHER
    }

    enum class CountShape { VALID, MISSING, INVALID, NOT_APPLICABLE }
    fun countShape(grammar: Grammar, syncCount: String?, mailboxCount: String?): CountShape {
        val raw = when (grammar) {
            Grammar.SYNC_NM, Grammar.SYNC_MBU -> syncCount
            Grammar.MBOXUPDATE -> mailboxCount
            else -> return CountShape.NOT_APPLICABLE
        }
        if (raw == null) return CountShape.MISSING
        if (raw.isEmpty() || raw.length > 9 || raw.any { it !in '0'..'9' } || raw.toIntOrNull() == null) return CountShape.INVALID
        return CountShape.VALID
    }

    fun count(event: String?, trigger: String?, syncCount: String?, mailboxCount: String?): Int? {
        val raw = when (event) {
            "SYNC" -> if (trigger == "NM" || trigger == "MBU") syncCount else null
            "MBOXUPDATE" -> mailboxCount
            else -> null
        } ?: return null
        // Missing or invalid must not clear a real waiting indication; do not accept signed/overflow integers.
        if (raw.isEmpty() || raw.length > 9 || raw.any { it !in '0'..'9' }) return null
        return CarrierVoicemailPolicy.displayCount(raw.toIntOrNull() ?: return null)
    }

    /** Two independent sources, so an MWI zero refresh cannot wipe an active VVM indication. */
    fun merge(mwi: Int, vvm: Int): Int = when {
        mwi > 0 || vvm > 0 -> maxOf(mwi, vvm)
        mwi == -1 || vvm == -1 -> -1
        else -> 0
    }
}
