// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.system

import kotlin.math.abs
import kotlin.math.roundToInt

/** One instance per text chunk. Preserve joins between native blocks. */
internal class PassagePause(
    text: CharSequence, rate: Float, preserveTail: Boolean,
) {
    enum class Edges { KEEP, TRIM, COMPRESS }

    companion object {
        const val COMPRESSED_SCALE = .85f
        private const val LONG_GAP = 4_800 // 200 ms at 24 kHz
        private const val NEAR_ZERO = 327 // 0.01 of full scale
        private const val FADE = 48 // 2 ms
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
    private val sentenceEnd = !preserveTail && tail == null
    private var first = true
    // Track the output of ordinary trimming in parallel, even while preserving
    // edges or extending pauses. A later block restores the prior reference tail.
    private var referenceHeld = 0
    var referenceSamples = 0L
        private set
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

    // Compress only long, continuous low-amplitude runs. Require a quiet core
    // at the cut too, so sustained low-level voiced material is left alone.
    private data class Cut(val start: Int, val count: Int)

    // Cover every removed sample with the same stricter gate used for edge
    // trimming, including the last partial frame and the splice margins.
    private fun quietCore(a: ShortArray, from: Int, end: Int): Boolean {
        var pos = from
        while (pos + FRAME < end) {
            if (!quietFrame(a, pos)) return false
            pos += FRAME
        }
        return quietFrame(a, end - FRAME)
    }

    private fun cuts(a: ShortArray, start: Int, end: Int): List<Cut> {
        val cuts = ArrayList<Cut>()
        var i = start
        while (i < end) {
            if (a[i].toInt() !in -NEAR_ZERO..NEAR_ZERO) {
                i++
                continue
            }
            val from = i
            while (i < end && a[i].toInt() in -NEAR_ZERO..NEAR_ZERO) i++
            val length = i - from
            // Never treat a native block's head as an internal pause.
            if (length < LONG_GAP || from - start < 2 * FRAME) continue
            val remove = (length * (1f - COMPRESSED_SCALE)).roundToInt()
            if (i == end) {
                // Keep continuation caps independent of compression. Hold just
                // the final suffix until another native block proves it interior.
                if (!sentenceEnd) continue
                val desired = end - remove
                if (!quietCore(a, desired - FRAME, end)) continue
                // End near zero without changing a single sample at a block join.
                var cut = desired
                for (j in 1..FRAME) {
                    if (abs(a[cut - 1].toInt()) <= 2) break
                    val left = desired - j
                    val right = desired + j
                    if (abs(a[left - 1].toInt()) < abs(a[cut - 1].toInt())) cut = left
                    if (abs(a[right - 1].toInt()) < abs(a[cut - 1].toInt())) cut = right
                }
                cuts.add(Cut(cut, end - cut))
            } else if (end - i >= 2 * FRAME) {
                val cut = from + (length - remove) / 2
                if (quietCore(a, cut - FRAME, cut + remove + FRAME)) {
                    cuts.add(Cut(cut, remove))
                }
            }
        }
        return cuts
    }

    fun process(a: ShortArray, shouldTrim: (Int) -> Boolean = { true }): ShortArray =
        render(a) { if (shouldTrim(it)) Edges.TRIM else Edges.KEEP }

    // The decision sees the playable sample count after ordinary edge cuts.
    fun render(a: ShortArray, decide: (Int) -> Edges): ShortArray {
        val before = pending
        pending = ShortArray(0)
        val leading = if (first) quiet(a, false) else 0
        first = false
        val trailing = if (tail != null) quiet(a, true) else 0
        val hasSpeech = a.size - leading - trailing >= 2 * FRAME
        val start = if (hasSpeech) (leading - head).coerceAtLeast(0) else 0
        val end = if (hasSpeech) a.size - (trailing - (tail ?: 0)).coerceAtLeast(0) else a.size
        val candidate = referenceHeld + end - start
        referenceSamples += candidate
        referenceHeld = a.size - end
        val edges = decide(candidate)
        if (edges == Edges.KEEP) return if (before.isEmpty()) a else before + a
        val cuts = if (edges == Edges.COMPRESS && hasSpeech) cuts(a, start, end) else emptyList()
        // Restore any held suffix verbatim if another native block follows.
        val finalCut = cuts.lastOrNull()?.takeIf { it.start + it.count == end }
        val limit = finalCut?.start ?: end
        if (limit < a.size) pending = a.copyOfRange(limit, a.size)
        if (start == 0 && end == a.size && before.isEmpty() && cuts.isEmpty()) return a
        val out = ShortArray(before.size + end - start - cuts.sumOf { it.count })
        before.copyInto(out)
        var src = start
        var dst = before.size
        for (cut in cuts) {
            if (cut === finalCut) break
            a.copyInto(out, dst, src, cut.start)
            dst += cut.start - src
            src = cut.start + cut.count
            // Blend across the splice, entirely within the quiet run.
            for (j in 0 until FADE) {
                val k = dst - FADE + j
                out[k] = ((out[k] * (FADE - j) + a[src - FADE + j] * j) / FADE).toShort()
            }
        }
        a.copyInto(out, dst, src, limit)
        if (start > 0) for (i in 0 until FADE) out[i] = (out[i] * i / FADE).toShort()
        return out
    }
}
