package com.glasssuite.xposed.hooks.whatsapp

/**
 * Clean-room, pure-JVM Unicode emoji sequence detector (MIT License).
 *
 * Determines whether `text[start..end)` consists exclusively of one or more valid
 * Unicode emoji sequences (standard BMP/SMP pictographs, regional indicator flags,
 * ZWJ sequences, Fitzpatrick skin-tone modifiers, variation selectors `U+FE0F`/`U+FE0E`,
 * keycap combos `[0-9#*] + U+FE0F? + U+20E3`, and subdivision flag tag sequences).
 *
 * Strictly rejects plain text, bare digits without `U+20E3`, whitespace, unpaired
 * surrogates, and `\uFFFC` object replacement characters so WhatsApp inline UI icons
 * and badges remain untouched.
 */
object EmojiDetector {

    private const val ZWJ = 0x200D
    private const val KEYCAP_COMBINING = 0x20E3
    private const val VS15_TEXT = 0xFE0E
    private const val VS16_EMOJI = 0xFE0F
    private const val OBJECT_REPLACEMENT = 0xFFFC
    private const val REPLACEMENT_CHAR = 0xFFFD
    private const val WAVING_BLACK_FLAG = 0x1F3F4
    private const val TAG_CANCEL = 0xE007F

    @JvmOverloads
    fun isPureEmojiSequence(
        text: CharSequence?,
        start: Int = 0,
        end: Int = text?.length ?: 0,
    ): Boolean {
        if (text == null || start < 0 || end <= start || end > text.length) return false

        var index = start
        var hasEmoji = false
        var lastWasBaseEmoji = false
        var expectAfterZwj = false
        var inSubdivisionTagBase = false
        var hasOpenSubdivisionTags = false
        var regionalIndicatorRun = 0

        while (index < end) {
            val ch = text[index]
            if (ch.isLowSurrogate()) return false
            val cp: Int
            val step: Int
            if (ch.isHighSurrogate()) {
                if (index + 1 >= end) return false
                val low = text[index + 1]
                if (!low.isLowSurrogate()) return false
                cp = Character.toCodePoint(ch, low)
                step = 2
            } else {
                cp = ch.code
                step = 1
            }

            // Reject object replacement placeholders, invalid chars, and whitespace immediately.
            if (cp == OBJECT_REPLACEMENT || cp == REPLACEMENT_CHAR) return false
            if (cp <= 0x0020 || cp == 0x00A0 || Character.isWhitespace(cp)) return false

            // Ignore invisible Unicode directional / zero-width format marks (e.g. U+200E LTR mark
            // around single-emoji strings), while still requiring at least one real emoji overall.
            if (isInvisibleFormatMark(cp)) {
                index += step
                continue
            }

            // Subdivision flag tags must end with TAG_CANCEL before another sequence starts.
            if (hasOpenSubdivisionTags && cp !in 0xE0020..0xE007F) {
                return false
            }

            // Regional indicator flags must come in pairs (2 code points per flag).
            if (!isRegionalIndicator(cp) && regionalIndicatorRun % 2 != 0) {
                return false
            }

            when {
                // 1. Keycap sequence: [0-9#*] + U+FE0F? + U+20E3
                isKeycapBase(cp) -> {
                    val consumed = matchKeycapTail(text, index + step, end)
                    if (consumed == 0) return false // bare digit / '#' / '*' without U+20E3
                    hasEmoji = true
                    lastWasBaseEmoji = true // allow trailing VS16 if emitted after U+20E3
                    expectAfterZwj = false
                    inSubdivisionTagBase = false
                    regionalIndicatorRun = 0
                    index += step + consumed
                    continue
                }

                // 2. Regional Indicator Symbol (country flags: pairs of U+1F1E6..U+1F1FF)
                isRegionalIndicator(cp) -> {
                    if (expectAfterZwj) {
                        // Flags can theoretically follow ZWJ in custom sequences, clear expectation
                        expectAfterZwj = false
                    }
                    regionalIndicatorRun++
                    if (regionalIndicatorRun % 2 == 0) {
                        hasEmoji = true
                    }
                    lastWasBaseEmoji = false
                    inSubdivisionTagBase = false
                }

                // 3. Subdivision Flag Tag characters (U+E0020..U+E007E) and Cancel Tag (U+E007F)
                cp in 0xE0020..0xE007E -> {
                    if (!inSubdivisionTagBase) return false
                    hasOpenSubdivisionTags = true
                    lastWasBaseEmoji = false
                }

                cp == TAG_CANCEL -> {
                    if (!inSubdivisionTagBase || !hasOpenSubdivisionTags) return false
                    hasOpenSubdivisionTags = false
                    inSubdivisionTagBase = false
                    lastWasBaseEmoji = false
                }

                // 4. Variation Selectors (U+FE0F / U+FE0E)
                cp == VS16_EMOJI || cp == VS15_TEXT -> {
                    if (!lastWasBaseEmoji) return false
                }

                // 5. Fitzpatrick Skin-Tone Modifiers (U+1F3FB..U+1F3FF)
                isSkinToneModifier(cp) -> {
                    if (!lastWasBaseEmoji) return false
                    inSubdivisionTagBase = false
                }

                // 6. Zero-Width Joiner (U+200D)
                cp == ZWJ -> {
                    if (!hasEmoji || expectAfterZwj || hasOpenSubdivisionTags) return false
                    expectAfterZwj = true
                    lastWasBaseEmoji = false
                    inSubdivisionTagBase = false
                }

                // 7. Standard BMP & SMP Emoji / Extended Pictographic blocks
                isPrimaryEmoji(cp) -> {
                    hasEmoji = true
                    lastWasBaseEmoji = true
                    expectAfterZwj = false
                    inSubdivisionTagBase = (cp == WAVING_BLACK_FLAG)
                }

                // Anything else (Latin letters, punctuation, other scripts, private-use icons, etc.)
                else -> return false
            }

            index += step
        }

        if (expectAfterZwj || hasOpenSubdivisionTags || regionalIndicatorRun % 2 != 0) {
            return false
        }
        return hasEmoji
    }

    /**
     * Checks whether `text[afterBase..end)` starts with `[U+FE0F | U+FE0E]? + U+20E3`.
     * Returns the number of UTF-16 `Char` units consumed (`1` or `2`), or `0` if not a keycap.
     */
    private fun matchKeycapTail(text: CharSequence, afterBase: Int, end: Int): Int {
        if (afterBase >= end) return 0
        val next = text[afterBase].code
        if (next == KEYCAP_COMBINING) return 1
        if ((next == VS16_EMOJI || next == VS15_TEXT) && afterBase + 1 < end && text[afterBase + 1].code == KEYCAP_COMBINING) {
            return 2
        }
        return 0
    }

    /**
     * Strips surrounding whitespace and invisible directional format marks from [text] and
     * returns the clean Unicode emoji sequence if and only if it is a pure emoji sequence.
     */
    fun extractPureEmoji(text: CharSequence?): String? {
        if (text == null || text.isEmpty() || text.length > 64) return null
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                val cp = Character.toCodePoint(ch, text[i + 1])
                if (!isInvisibleFormatMark(cp) && !Character.isWhitespace(cp) && cp > 0x0020 && cp != 0x00A0) {
                    sb.append(ch).append(text[i + 1])
                }
                i += 2
            } else {
                val cp = ch.code
                if (!isInvisibleFormatMark(cp) && !Character.isWhitespace(cp) && cp > 0x0020 && cp != 0x00A0) {
                    sb.append(ch)
                }
                i++
            }
        }
        val candidate = sb.toString()
        return if (candidate.isNotEmpty() && isPureEmojiSequence(candidate, 0, candidate.length)) {
            candidate
        } else {
            null
        }
    }

    private fun isInvisibleFormatMark(cp: Int): Boolean =
        cp == 0x200B || cp == 0x200E || cp == 0x200F ||
            cp in 0x202A..0x202E || cp == 0x2060 || cp in 0x2066..0x2069 || cp == 0xFEFF

    private fun isKeycapBase(cp: Int): Boolean =
        cp == 0x0023 || cp == 0x002A || cp in 0x0030..0x0039

    private fun isRegionalIndicator(cp: Int): Boolean =
        cp in 0x1F1E6..0x1F1FF

    private fun isSkinToneModifier(cp: Int): Boolean =
        cp in 0x1F3FB..0x1F3FF

    private fun isPrimaryEmoji(cp: Int): Boolean = when (cp) {
        0x00A9, 0x00AE -> true // © ®
        0x203C, 0x2049 -> true // ‼ ⁉
        0x2122, 0x2139 -> true // ™ ℹ
        in 0x2194..0x2199 -> true // ↔..↙
        in 0x21A9..0x21AA -> true // ↩ ↪
        in 0x231A..0x231B -> true // ⌚ ⌛
        0x2328, 0x23CF -> true // ⌨ ⏏
        in 0x23E9..0x23F3 -> true // ⏩..⏳
        in 0x23F8..0x23FA -> true // ⏸..⏺
        0x24C2 -> true // Ⓜ
        in 0x25AA..0x25AB -> true // ▪ ▫
        0x25B6, 0x25C0 -> true // ▶ ◀
        in 0x25FB..0x25FE -> true // ◻..◾
        in 0x2600..0x27BF -> true // Misc Symbols & Dingbats (☀..➿, ❤, ✈, ✅, ✨, etc.)
        in 0x2934..0x2935 -> true // ⤴ ⤵
        in 0x2B05..0x2B07 -> true // ⬅..⬇
        in 0x2B1B..0x2B1C -> true // ⬛ ⬜
        0x2B50, 0x2B55 -> true // ⭐ ⭕
        0x3030, 0x303D -> true // 〰 〽
        0x3297, 0x3299 -> true // ㊗ ㊙
        0x1F004, 0x1F0CF -> true // 🀄 🃏
        in 0x1F170..0x1F171 -> true // 🅰 🅱
        in 0x1F17E..0x1F17F -> true // 🅾 🅿
        0x1F18E -> true // 🆎
        in 0x1F191..0x1F19A -> true // 🆑..🆚
        in 0x1F201..0x1F202 -> true // 🈁 🈂
        0x1F21A, 0x1F22F -> true // 🈚 🈯
        in 0x1F232..0x1F23A -> true // 🈲..🈺
        in 0x1F250..0x1F251 -> true // 🉐 🉑
        in 0x1F300..0x1F5FF -> true // Misc Symbols and Pictographs
        in 0x1F600..0x1F64F -> true // Emoticons
        in 0x1F680..0x1F6FF -> true // Transport and Map Symbols
        in 0x1F7E0..0x1F7EB, 0x1F7F0 -> true // Geometric Shapes Extended
        in 0x1F900..0x1F9FF -> true // Supplemental Symbols and Pictographs
        in 0x1FA00..0x1FAFF -> true // Chess Symbols & Symbols and Pictographs Extended-A
        else -> false
    }
}
