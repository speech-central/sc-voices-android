// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import kotlin.math.roundToInt

/** One instance per text chunk. Preserve joins between native blocks. */
internal class PassagePause(
    text: CharSequence, rate: Float, preserveTail: Boolean,
    mode: PausePolicy.Mode = PausePolicy.Mode.FULL,
) {
    companion object {
        private const val FRAME = 120 // 5 ms at 24 kHz
        private const val HEAD_MS = 50
        private fun targetMs(text: CharSequence, mode: PausePolicy.Mode): Int? {
            var bracket = false
            for (i in text.indices.reversed()) {
                val c = text[i]
                if (c.isWhitespace() || c in "\"'”’»›」』") continue
                if (c in ")]}）】") { bracket = true; continue }
                if (c in ",，、،") return 160
                if (mode == PausePolicy.Mode.COMMA_ONLY) return null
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
    private val trimHead = mode == PausePolicy.Mode.FULL
    private val head = samples(HEAD_MS)
    private val tail = if (preserveTail) null else targetMs(text, mode)?.let { samples(it - HEAD_MS) }
    private var first = true
    private var pending = ShortArray(0)

    // Stop at the first active frame, even for a brief consonant or breath.
    private fun quiet(a: ShortArray, reverse: Boolean): Int {
        var n = 0
        while (n + FRAME <= a.size) {
            val start = if (reverse) a.size - n - FRAME else n
            var energy = 0L
            for (i in start until start + FRAME) {
                val v = a[i].toInt()
                if (v !in -256..256) return n
                energy += v * v
            }
            if (energy > 32L * 32 * FRAME) break
            n += FRAME
        }
        return n
    }

    fun process(a: ShortArray): ShortArray {
        if (!trimHead && tail == null) return a
        val before = pending
        pending = ShortArray(0)
        val leading = if (trimHead && first) quiet(a, false) else 0
        first = false
        val trailing = if (tail != null) quiet(a, true) else 0
        if (a.size - leading - trailing < 2 * FRAME) return if (before.isEmpty()) a else before + a
        val start = (leading - head).coerceAtLeast(0)
        val end = a.size - (trailing - (tail ?: 0)).coerceAtLeast(0)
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
