package com.shomer.phone.vvm

import java.io.IOException
import java.util.Locale

/** Parse top-level FETCH attributes, ignoring nested quoted text when finding identity/flags. */
internal object ImapFetchFields {
    fun parse(line: String): Map<String, String> {
        fun invalid(): Nothing = throw IOException("Malformed IMAP FETCH")
        if (line.length > 32768) invalid()
        val prefix = Regex("^\\* [1-9][0-9]* FETCH \\(", RegexOption.IGNORE_CASE).find(line) ?: invalid()
        var i = prefix.range.last + 1
        fun skip() { while (i < line.length && line[i] == ' ') i++ }
        fun quoted() {
            i++
            while (i < line.length) {
                when (line[i++]) {
                    '\\' -> if (i++ >= line.length) invalid()
                    '"' -> return
                }
            }
            invalid()
        }
        fun list() {
            var depth = 0
            do {
                if (i >= line.length) invalid()
                when (line[i]) {
                    '(' -> { depth++; i++; if (depth > 24) invalid() }
                    ')' -> { depth--; i++ }
                    '"' -> quoted()
                    else -> i++
                }
            } while (depth > 0)
        }
        val fields = linkedMapOf<String, String>()
        while (true) {
            skip()
            if (i >= line.length) invalid()
            if (line[i] == ')') {
                i++; skip()
                if (i != line.length) invalid()
                return fields
            }
            val start = i
            while (i < line.length && line[i] !in " ()[]") i++
            if (start == i) invalid()
            if (i < line.length && line[i] == '[') {
                i++
                while (i < line.length && line[i] != ']') {
                    if (line[i] == '"') quoted() else i++
                }
                if (i >= line.length) invalid()
                i++
            }
            val key = line.substring(start, i).uppercase(Locale.ROOT)
            if (i >= line.length || line[i] != ' ') invalid()
            skip()
            val valueStart = i
            if (i >= line.length) invalid()
            when (line[i]) {
                '(' -> list()
                '"' -> quoted()
                else -> while (i < line.length && line[i] !in " ()") i++
            }
            if (i == valueStart || fields.put(key, line.substring(valueStart, i)) != null || fields.size > 32) invalid()
            if (i < line.length && line[i] !in " )") invalid()
        }
    }

    fun flags(fields: Map<String, String>): Set<String> {
        val raw = fields["FLAGS"] ?: throw IOException("Missing message flags")
        if (!raw.startsWith('(') || !raw.endsWith(')')) throw IOException("Invalid message flags")
        return raw.substring(1, raw.length - 1).split(' ').filter(String::isNotBlank)
            .map { it.uppercase(Locale.ROOT) }.toSet().also { flags ->
                if (flags.any { flag -> flag.any { it !in '!'..'~' || it in "()\"[]{}" } })
                    throw IOException("Invalid message flags")
            }
    }
}
