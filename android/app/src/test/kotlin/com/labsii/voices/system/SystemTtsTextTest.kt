/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.labsii.voices.system

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTtsTextTest {
    @Test
    fun `empty text has no chunks`() {
        assertTrue(SystemTtsText.chunks("  \n ", Locale.ENGLISH).isEmpty())
    }

    @Test
    fun `sentences are separated and long input is bounded`() {
        val text = "First sentence. Second sentence! " + "word ".repeat(100)
        val chunks = SystemTtsText.chunks(text, Locale.ENGLISH)

        assertEquals("First sentence.", chunks[0])
        assertEquals("Second sentence!", chunks[1])
        assertTrue(chunks.all { it.length <= 320 })
        assertEquals(text.replace(Regex("\\s+"), " ").trim(), chunks.joinToString(" "))
    }

    @Test
    fun `hard splitting does not break a surrogate pair`() {
        val text = "a".repeat(319) + "🙂".repeat(10)
        val chunks = SystemTtsText.chunks(text, Locale.ENGLISH)

        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.none { it.lastOrNull()?.let { char -> Character.isHighSurrogate(char) } == true })
    }

    @Test
    fun `a phoneme mark is never split`() {
        val mark = "[Avada Kedavra](/ɐvˈɑːdə kɪdˈɑːvɹə/)"
        val joined = mark.replace(' ', '_')
        assertEquals(listOf("He cried $joined!", "Then left."),
            SystemTtsText.chunks("He cried $mark! Then left.", Locale.ENGLISH, true))
        for (words in 50..64) {
            val chunks = SystemTtsText.chunks("word ".repeat(words) + mark + " word".repeat(60), Locale.ENGLISH, true)
            assertTrue(chunks.all { it.length <= 320 })
            assertEquals(1, chunks.count { joined in it })
        }
    }

    @Test
    fun `no sentence ends inside a phoneme mark`() {
        for (mark in listOf("[St. John](/sˈɪndʒən/)", "[What? No!](/wˈʌt? nˈoʊ!/)", "[J. K. Potter](/dʒˈeɪ. kˈeɪ. pˈɑːɾɚ/)")) {
            assertEquals(listOf("Then ${mark.replace(' ', '_')} spoke.", "He left."),
                SystemTtsText.chunks("Then $mark spoke. He left.", Locale.US, true))
        }
    }

    @Test
    fun `a long link is still cut at spaces`() {
        val text = "[" + "word ".repeat(80) + "end](/about/)"
        val chunks = SystemTtsText.chunks(text, Locale.ENGLISH, true)
        assertTrue(chunks.all { it.length <= 320 })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun `other brackets keep their spaces`() {
        val text = "See [the note](page two) and [a b] (/c d/)."
        assertEquals(listOf(text), SystemTtsText.chunks(text, Locale.ENGLISH, true))
    }

    @Test
    fun `a phoneme mark is ordinary text unless asked for`() {
        val text = "He cried [Avada Kedavra](/ɐvˈɑːdə kɪdˈɑːvɹə/)!"
        assertEquals(listOf(text), SystemTtsText.chunks(text, Locale.ENGLISH))
    }

    @Test
    fun `reported Alice sentence is bounded at a clause without losing text`() {
        val text = "but when the Rabbit actually took a watch out of its waistcoat-pocket, and looked at it, " +
            "and then hurried on, Alice started to her feet, for it flashed across her mind that she had " +
            "never before seen a rabbit with either a waistcoat-pocket, or a watch to take out of it, " +
            "and burning with curiosity, she ran across the field after it, and fortunately was just " +
            "in time to see it pop down a large rabbit-hole under the hedge."
        val chunks = SystemTtsText.chunks(text, Locale.US)
        assertEquals(listOf(297, 123), chunks.map { it.length })
        assertTrue(chunks.first().endsWith("curiosity,"))
        assertEquals(text, chunks.joinToString(" "))
    }
}
