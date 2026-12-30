// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import kotlin.math.roundToInt

/** One instance per text chunk. Preserve joins between native blocks. */
internal class PassagePause(
    text: CharSequence, rate: Float, preserveTail: Boolean,
) {
    companion object {
        private const val FRAME = 120 // 5 ms at 24 kHz
        private const val HEAD_MS = 50
        private const val MIN_GAP = 10 * FRAME // 50 ms, avoid short consonant closures

        private fun quietFrame(a: ShortArray, start: Int): Boolean {
            var energy = 0L
            for (i in start until start + FRAME) {
                val v = a[i].toInt()
                if (v !in -256..256) return false
                energy += v * v
            }
            return energy <= 32L * 32 * FRAME
        }

        // Extend only quiet intervals bounded by active audio in this PCM block.
        // Neither block edge is a proven internal gap. Do not hold up delivery
        // to look ahead into another block or append silence at request end.
        fun extendInternal(a: ShortArray, scale: Float): ShortArray {
            if (scale <= 1f || !scale.isFinite() || a.size < MIN_GAP + 4 * FRAME) return a
            val fraction = scale.coerceAtMost(1.3f) - 1f
            val cuts = ArrayList<Pair<Int, Int>>()
            var extra = 0
            var active = 0
            var gapStart = -1
            var pos = 0
            while (pos <= a.size - FRAME) {
                if (quietFrame(a, pos)) {
                    if (active != 0) gapStart = if (active >= 2) pos else -1
                    active = 0
                } else {
                    active++
                    if (active == 2 && gapStart >= 0) {
                        val length = pos - FRAME - gapStart
                        if (length >= MIN_GAP) {
                            val add = (length * fraction).roundToInt()
                            cuts.add((gapStart + length / 2) to add)
                            extra += add
                        }
                        gapStart = -1
                    }
                }
                pos += FRAME
            }
            if (extra == 0) return a
            val out = ShortArray(a.size + extra)
            var src = 0
            var dst = 0
            for ((cut, count) in cuts) {
                a.copyInto(out, dst, src, cut)
                dst += cut - src
                // Ramp only the new samples to/from zero over up to 2 ms.
                val ramp = minOf(48, count / 2)
                for (i in 0 until ramp) {
                    out[dst + i] = (a[cut - 1] * (ramp - i) / ramp).toShort()
                    out[dst + count - 1 - i] = (a[cut] * (ramp - i) / ramp).toShort()
                }
                dst += count
                src = cut
            }
            a.copyInto(out, dst, src)
            return out
        }

        private fun targetMs(text: CharSequence): Int? {
            var bracket = false
            for (i in text.indices.reversed()) {
                val c = text[i]
                if (c.isWhitespace() || c in "\"'”’»›」』") continue
                if (c in ")]}）】") { bracket = true; continue }
                if (c in ",，、،") return 160
                return when (c) {
                    '.', '!', '?', '…', '。', '！', '？', '؟', '।' -> null
                    ';', '；', '؛' -> 280
                    ':', '：' -> 260
                    '—', '–' -> 220
                    else -> if (bracket) 140 else 120
                }
            }
            return null
        }
    }

    private fun samples(ms: Int) = (ms * 24f / speed).roundToInt().coerceAtLeast(480)
    private val speed = rate.coerceIn(0.5f, 6f)
    private val head = samples(HEAD_MS)
    private val tail = if (preserveTail) null else targetMs(text)?.let { samples(it - HEAD_MS) }
    private var first = true
    private var pending = ShortArray(0)

    // Stop at the first active frame, even for a brief consonant or breath.
    private fun quiet(a: ShortArray, reverse: Boolean): Int {
        var n = 0
        while (n + FRAME <= a.size) {
            val start = if (reverse) a.size - n - FRAME else n
            if (!quietFrame(a, start)) break
            n += FRAME
        }
        return n
    }

    // The decision sees the playable sample count after the proposed cuts.
    fun process(a: ShortArray, shouldTrim: (Int) -> Boolean = { true }): ShortArray {
        val before = pending
        pending = ShortArray(0)
        val leading = if (first) quiet(a, false) else 0
        first = false
        val trailing = if (tail != null) quiet(a, true) else 0
        val hasSpeech = a.size - leading - trailing >= 2 * FRAME
        val start = if (hasSpeech) (leading - head).coerceAtLeast(0) else 0
        val end = if (hasSpeech) a.size - (trailing - (tail ?: 0)).coerceAtLeast(0) else a.size
        if (!shouldTrim(before.size + end - start)) return if (before.isEmpty()) a else before + a
        // A native command can emit several blocks. Restore the held suffix
        // verbatim if another block follows. Drop it only at text chunk end.
        if (end < a.size) pending = a.copyOfRange(end, a.size)
        if (start == 0 && end == a.size && before.isEmpty()) return a
        val out = ShortArray(before.size + end - start)
        before.copyInto(out)
        a.copyInto(out, before.size, start, end)
        if (start > 0) for (i in 0 until 48) out[i] = (out[i] * i / 48).toShort()
        return out
    }
}
