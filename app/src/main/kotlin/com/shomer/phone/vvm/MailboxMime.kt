package com.shomer.phone.vvm

import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale

/** Conservative OMTP MIME subset. No HTML, URLs, remote resource resolution or attachment execution. */
internal object MailboxMime {
    data class Metadata(val key: VvmMailboxPolicy.MessageKey, val seen: Boolean, val number: String,
                        val dateMs: Long, val durationSeconds: Int) {
        override fun toString() = "Metadata(redacted)"
    }
    data class Audio(val type: String, val bytes: ByteArray) {
        override fun toString() = "Audio(redacted)"
    }
    private val types = setOf("audio/amr", "audio/amr-wb", "audio/wav", "audio/x-wav", "audio/mpeg", "audio/mp4", "audio/3gpp")
    private fun headerMap(header: String): Map<String, String>? {
        if (header.length > 32768) return null
        val map = LinkedHashMap<String, String>()
        val unfolded = header.replace(Regex("\r\n[ \t]+"), " ")
        for (line in unfolded.split("\r\n")) {
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val name = line.substring(0, colon).lowercase(Locale.ROOT)
            if (!Regex("[a-z0-9-]+").matches(name)) return null
            if (name !in setOf("from", "date", "content-duration", "content-type", "content-transfer-encoding")) continue
            if (map.containsKey(name)) return null
            map[name] = line.substring(colon + 1).trim()
        }
        return map
    }

    fun metadata(bytes: ByteArray, key: VvmMailboxPolicy.MessageKey, seen: Boolean, internalDate: String? = null): Metadata? {
        if (bytes.size > 32768) return null
        val header = headerMap(bytes.toString(Charsets.ISO_8859_1).substringBefore("\r\n\r\n")) ?: return null
        val from = header["from"].orEmpty()
        // Exact caller address, not a name or display-text URI. Unknown numbers remain blank.
        val addr = if ('<' in from && '>' in from) from.substringAfter('<').substringBefore('>') else from
        val candidate = addr.substringBefore('@').trim()
        val number = candidate.takeIf { Regex("\\+?[0-9]{1,32}").matches(it) }.orEmpty()
        fun dateMs(date: String, patterns: List<String>): Long? = patterns.firstNotNullOfOrNull { pattern ->
            val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val pos = java.text.ParsePosition(0)
            formatter.parse(date, pos)?.time?.takeIf { pos.index == date.length && it >= 0 }
        }
        // RFC 5322 permits absent weekday/seconds. If absent, use authenticated INTERNALDATE.
        val ms = header["date"]?.let { dateMs(it, listOf("EEE, d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm Z", "d MMM yyyy HH:mm Z")) }
            ?: internalDate?.takeIf { it.startsWith('"') && it.endsWith('"') }
                ?.let { dateMs(it.substring(1, it.length - 1).trim(), listOf("d-MMM-yyyy HH:mm:ss Z")) }
            ?: return null
        val duration = header["content-duration"]?.toIntOrNull()?.coerceIn(0, 86400) ?: 0
        return Metadata(key, seen, number, ms, duration)
    }

    private fun hasAudioSignature(mime: String, data: ByteArray): Boolean {
        fun at(offset: Int, text: String): Boolean {
            val signature = text.toByteArray(Charsets.US_ASCII)
            return data.size >= offset + signature.size && signature.indices.all { data[offset + it] == signature[it] }
        }
        return when (mime) {
            "audio/amr" -> at(0, "#!AMR\n")
            "audio/amr-wb" -> at(0, "#!AMR-WB\n")
            "audio/wav", "audio/x-wav" -> at(0, "RIFF") && at(8, "WAVE")
            "audio/mpeg" -> at(0, "ID3") || (data.size >= 2 && (data[0].toInt() and 0xff) == 0xff && (data[1].toInt() and 0xe0) == 0xe0)
            "audio/mp4", "audio/3gpp" -> at(4, "ftyp")
            else -> false
        }
    }

    private fun decodeAudio(mime: String, headers: Map<String, String>, encodedBody: String): Audio? {
        if (!headers["content-transfer-encoding"].equals("base64", true)) return null
        val encoded = encodedBody.replace("\r\n", "")
        if (!Regex("[A-Za-z0-9+/=]+").matches(encoded)) return null
        val data = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        if (data.size !in 1..VvmMailboxPolicy.MAX_AUDIO || !hasAudioSignature(mime, data)) return null
        return Audio(mime, data)
    }

    fun audio(raw: ByteArray): Audio? {
        if (raw.size !in 1..VvmMailboxPolicy.MAX_RAW_MESSAGE) return null
        val text = raw.toString(Charsets.ISO_8859_1)
        val split = text.indexOf("\r\n\r\n")
        if (split <= 0) return null
        val headers = headerMap(text.substring(0, split)) ?: return null
        val type = headers["content-type"] ?: return null
        val singleType = type.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (singleType in types) return decodeAudio(singleType, headers, text.substring(split + 4))
        if (!type.startsWith("multipart/", true)) return null
        val boundary = Regex("(?i)(?:^|;)\\s*boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))").find(type)
            ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: return null
        if (boundary.length !in 1..70 || boundary.any { it.code !in 33..126 }) return null
        val marker = "--$boundary"
        val body = text.substring(split + 4)
        val delimited = "\r\n" + body
        val boundaryLines = Regex("\\r\\n" + Regex.escape(marker) + "(--)?(?=\\r\\n|$)").findAll(delimited).toList()
        if (boundaryLines.size !in 2..17 || boundaryLines.last().groupValues[1] != "--" ||
            boundaryLines.dropLast(1).any { it.groupValues[1].isNotEmpty() }) return null
        val audio = ArrayList<Audio>()
        val actual = boundaryLines.zipWithNext().map { (a, b) ->
            delimited.substring(a.range.last + 1, b.range.first)
        }
        for (part in actual) {
            if (!part.startsWith("\r\n")) return null
            val plain = part.removePrefix("\r\n")
            val end = plain.indexOf("\r\n\r\n")
            if (end <= 0) return null
            val h = headerMap(plain.substring(0, end)) ?: return null
            val mime = h["content-type"]?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: continue
            if (mime !in types) continue
            audio.add(decodeAudio(mime, h, plain.substring(end + 4)) ?: return null)
        }
        return audio.singleOrNull()
    }
}
