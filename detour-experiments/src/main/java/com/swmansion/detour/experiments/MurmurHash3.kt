package com.swmansion.detour.experiments

// MurmurHash3 x86 32-bit over the low byte of each UTF-16 code unit, as the React Native SDK and
// the dashboard hash. Not over UTF-8: a non-ASCII key must give the same bucket on every platform.
internal object MurmurHash3 {

    private const val C1 = 0xcc9e2d51.toInt()
    private const val C2 = 0x1b873593

    fun hash(key: String, seed: Int = 0): Long {
        var h1 = seed
        val remainder = key.length and 3
        val bytes = key.length - remainder

        var i = 0
        while (i < bytes) {
            var k1 = (key[i].code and 0xff) or
                ((key[i + 1].code and 0xff) shl 8) or
                ((key[i + 2].code and 0xff) shl 16) or
                ((key[i + 3].code and 0xff) shl 24)
            i += 4

            k1 *= C1
            k1 = k1.rotateLeft(15)
            k1 *= C2

            h1 = h1 xor k1
            h1 = h1.rotateLeft(13)
            h1 = h1 * 5 + 0xe6546b64.toInt()
        }

        var k1 = 0
        if (remainder == 3) k1 = k1 xor ((key[i + 2].code and 0xff) shl 16)
        if (remainder >= 2) k1 = k1 xor ((key[i + 1].code and 0xff) shl 8)
        if (remainder >= 1) {
            k1 = k1 xor (key[i].code and 0xff)
            k1 *= C1
            k1 = k1.rotateLeft(15)
            k1 *= C2
            h1 = h1 xor k1
        }

        h1 = h1 xor key.length
        h1 = h1 xor (h1 ushr 16)
        h1 *= 0x85ebca6b.toInt()
        h1 = h1 xor (h1 ushr 13)
        h1 *= 0xc2b2ae35.toInt()
        h1 = h1 xor (h1 ushr 16)

        return h1.toLong() and 0xffffffffL
    }
}
