package com.swmansion.detour.experiments

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

// Reads `?detour_experiments_force=<key>:<letter>` from a link, which may repeat. Debuggable builds only.
internal object CaptureLink {

    private const val FORCE_PARAM = "detour_experiments_force"

    // The only validation between an untrusted link and the forced variants. Never remove it.
    private val VARIANT_LETTER = Regex("^[A-Z]$")

    fun parseForcedVariants(url: String): Map<String, String> {
        val forced = LinkedHashMap<String, String>()
        val query = url.split("?").getOrNull(1)
        if (query.isNullOrEmpty()) return forced

        for (pair in query.split("&")) {
            val parts = pair.split("=")
            if (parts.size < 2) continue
            if (decode(parts[0]) != FORCE_PARAM) continue

            val value = (decode(parts[1]) ?: "").split(":")
            val key = value[0]
            if (key.isEmpty()) continue
            val variant = value.getOrNull(1)
            if (variant != null && VARIANT_LETTER.matches(variant)) forced[key] = variant
        }
        return forced
    }

    // `decodeURIComponent`: `+` stays a plus, and a malformed escape such as "%E0%A4%A" gives null.
    fun decode(value: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            if (value[i] != '%') {
                out.append(value[i])
                i += 1
                continue
            }
            val bytes = ByteArrayOutputStream()
            while (i < value.length && value[i] == '%') {
                if (i + 2 >= value.length) return null
                val high = hexDigit(value[i + 1])
                val low = hexDigit(value[i + 2])
                if (high < 0 || low < 0) return null
                bytes.write(high * 16 + low)
                i += 3
            }
            out.append(decodeUtf8(bytes.toByteArray()) ?: return null)
        }
        return out.toString()
    }

    // ASCII only: `Character.digit` would also read other scripts' digits.
    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun decodeUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
