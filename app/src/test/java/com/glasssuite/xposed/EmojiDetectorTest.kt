package com.glasssuite.xposed

import com.glasssuite.xposed.hooks.whatsapp.EmojiDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiDetectorTest {

    @Test
    fun matchesSingleStandardEmojisAndVariationSelectors() {
        assertTrue(EmojiDetector.isPureEmojiSequence("😀"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🚀"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🩷"))
        assertTrue(EmojiDetector.isPureEmojiSequence("❤️"))
        assertTrue(EmojiDetector.isPureEmojiSequence("☀️"))
        assertTrue(EmojiDetector.isPureEmojiSequence("⭐"))
        assertTrue(EmojiDetector.isPureEmojiSequence("©️"))
        assertTrue(EmojiDetector.isPureEmojiSequence("😀🎉🔥"))
    }

    @Test
    fun matchesZwjSequences() {
        assertTrue(EmojiDetector.isPureEmojiSequence("👨‍👩‍👧‍👦"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🏳️‍🌈"))
        assertTrue(EmojiDetector.isPureEmojiSequence("❤️‍🔥"))
        assertTrue(EmojiDetector.isPureEmojiSequence("😮‍💨"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🐦‍🔥"))
        assertTrue(EmojiDetector.isPureEmojiSequence("👩‍🔬"))
    }

    @Test
    fun matchesSkinToneModifiersAndCombinedZwjProfessions() {
        assertTrue(EmojiDetector.isPureEmojiSequence("👍🏻"))
        assertTrue(EmojiDetector.isPureEmojiSequence("👋🏽"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🙏🏿"))
        assertTrue(EmojiDetector.isPureEmojiSequence("👩🏽‍💻"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🧑🏻‍🤝‍🧑🏿"))
    }

    @Test
    fun matchesCountryAndSubdivisionFlags() {
        // Regional indicator flags
        assertTrue(EmojiDetector.isPureEmojiSequence("🇺🇸"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🇮🇳"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🇯🇵"))
        assertTrue(EmojiDetector.isPureEmojiSequence("🇺🇸🇮🇳"))

        // Subdivision tag flags: England (gbeng), Scotland (gbsct), Wales (gbwls)
        val england = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F"
        val scotland = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F"
        val wales = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC77\uDB40\uDC6C\uDB40\uDC73\uDB40\uDC7F"
        assertTrue(EmojiDetector.isPureEmojiSequence(england))
        assertTrue(EmojiDetector.isPureEmojiSequence(scotland))
        assertTrue(EmojiDetector.isPureEmojiSequence(wales))

        // Odd single regional indicator or unclosed subdivision tag should be rejected
        assertFalse(EmojiDetector.isPureEmojiSequence("\uD83C\uDDFA"))
        val unclosedTag = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62"
        assertFalse(EmojiDetector.isPureEmojiSequence(unclosedTag))
    }

    @Test
    fun matchesKeycapCombinationsAndRejectsPlainDigits() {
        assertTrue(EmojiDetector.isPureEmojiSequence("0\uFE0F\u20E3"))
        assertTrue(EmojiDetector.isPureEmojiSequence("1\uFE0F\u20E3"))
        assertTrue(EmojiDetector.isPureEmojiSequence("9\u20E3"))
        assertTrue(EmojiDetector.isPureEmojiSequence("#\uFE0F\u20E3"))
        assertTrue(EmojiDetector.isPureEmojiSequence("*\uFE0F\u20E3"))

        // Plain digits, '#', '*' without U+20E3 MUST be false
        assertFalse(EmojiDetector.isPureEmojiSequence("0"))
        assertFalse(EmojiDetector.isPureEmojiSequence("1"))
        assertFalse(EmojiDetector.isPureEmojiSequence("2026"))
        assertFalse(EmojiDetector.isPureEmojiSequence("#"))
        assertFalse(EmojiDetector.isPureEmojiSequence("*"))
        assertFalse(EmojiDetector.isPureEmojiSequence("#1"))
    }

    @Test
    fun matchesEmojiSliceInsideLargerSentence() {
        val msg = "Ship it 🚀🔥 today!"
        val start = msg.indexOf("🚀")
        val end = start + "🚀🔥".length
        assertTrue(EmojiDetector.isPureEmojiSequence(msg, start, end))
        assertFalse(EmojiDetector.isPureEmojiSequence(msg, 0, msg.length))

        // Real WhatsApp chat snippet ("Oke👍")
        val waSnippet = "Oke👍"
        assertTrue(EmojiDetector.isPureEmojiSequence(waSnippet, 3, waSnippet.length))
        assertFalse(EmojiDetector.isPureEmojiSequence(waSnippet, 0, waSnippet.length))

        // Single jumbo emoji with surrounding bidi directional marks ("\u200E🤗\u200E")
        assertTrue(EmojiDetector.isPureEmojiSequence("\u200E🤗\u200E"))
        org.junit.Assert.assertEquals("🤗", EmojiDetector.extractPureEmoji(" \u200E🤗\u200F "))
        org.junit.Assert.assertNull(EmojiDetector.extractPureEmoji(" \u200E "))
        org.junit.Assert.assertNull(EmojiDetector.extractPureEmoji("Contact 🤗"))
    }

    @Test
    fun rejectsMixedTextWhitespacePlaceholdersAndMalformedInputs() {
        // Mixed text + emoji
        assertFalse(EmojiDetector.isPureEmojiSequence("Hello 😀"))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀 world"))
        assertFalse(EmojiDetector.isPureEmojiSequence("1\uFE0F\u20E3st"))

        // Object replacement character (\uFFFC) used for WhatsApp inline UI icons/badges
        assertFalse(EmojiDetector.isPureEmojiSequence("\uFFFC"))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀\uFFFC"))
        assertFalse(EmojiDetector.isPureEmojiSequence("\uFFFC😀"))

        // Whitespace
        assertFalse(EmojiDetector.isPureEmojiSequence(" "))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀 🎉"))

        // Empty, null, invalid ranges, and bare modifiers/joiners
        assertFalse(EmojiDetector.isPureEmojiSequence(null))
        assertFalse(EmojiDetector.isPureEmojiSequence(""))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀", 1, 1))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀", -1, 2))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀", 0, 5))
        assertFalse(EmojiDetector.isPureEmojiSequence("\u200D"))
        assertFalse(EmojiDetector.isPureEmojiSequence("😀\u200D"))
        assertFalse(EmojiDetector.isPureEmojiSequence("\uFE0F"))
        assertFalse(EmojiDetector.isPureEmojiSequence("\uD83C\uDFFB"))
    }
}
