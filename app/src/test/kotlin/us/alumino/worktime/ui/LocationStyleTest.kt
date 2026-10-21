package us.alumino.worktime.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LocationStyleTest {

    @Test
    fun paletteHasTwelveDistinctOpaqueColours() {
        assertEquals(12, LocationStyle.PALETTE.size)
        assertEquals(12, LocationStyle.PALETTE.toSet().size)
        LocationStyle.PALETTE.forEach { assertEquals(0xFF, (it ushr 24) and 0xFF) }
        // 0 means "not styled yet" in the database.
        assertFalse(0 in LocationStyle.PALETTE)
    }

    @Test
    fun onColorPicksTheMoreContrastingOfBlackAndWhite() {
        assertEquals(LocationStyle.WHITE, LocationStyle.onColor(LocationStyle.BLACK))
        assertEquals(LocationStyle.BLACK, LocationStyle.onColor(LocationStyle.WHITE))
        assertEquals(LocationStyle.BLACK, LocationStyle.onColor(0xFFFFA000.toInt())) // amber
        assertEquals(LocationStyle.WHITE, LocationStyle.onColor(0xFF3949AB.toInt())) // indigo
    }

    @Test
    fun everyPaletteColourIsReadableWithItsOnColour() {
        for (c in LocationStyle.PALETTE) {
            val ratio = LocationStyle.contrast(c, LocationStyle.onColor(c))
            assertTrue("%08X: contrast %.2f".format(c, ratio), ratio >= 4.5)
        }
    }

    @Test
    fun randomColourPrefersUnusedOnes() {
        val used = LocationStyle.PALETTE.drop(1)
        repeat(20) {
            assertEquals(LocationStyle.PALETTE[0], LocationStyle.randomColor(used, Random(it)))
        }
        // All used: any palette colour.
        assertTrue(LocationStyle.randomColor(LocationStyle.PALETTE, Random(1)) in LocationStyle.PALETTE)
    }

    @Test
    fun iconsAreSingleDistinctNonEmojiCodePoints() {
        val icons = LocationStyle.ICONS
        assertEquals(icons.size, icons.toSet().size)
        assertEquals(LocationStyle.DEFAULT_ICON, icons[0])
        for (s in icons) {
            assertEquals("'$s' is one code point", 1, s.codePointCount(0, s.length))
            val cp = s.codePointAt(0)
            assertFalse("U+%04X is emoji-capable".format(cp), EMOJI.any { cp in it })
        }
    }

    companion object {
        /**
         * Emoji=Yes code points in U+2000–U+2BFF (Unicode emoji-data.txt), plus
         * symbols excluded by hand (☆ ★ ♪ ✚) because some fonts draw them in colour.
         */
        private val EMOJI: List<IntRange> = listOf(
            0x203C..0x203C, 0x2049..0x2049, 0x2122..0x2122, 0x2139..0x2139,
            0x2194..0x2199, 0x21A9..0x21AA, 0x231A..0x231B, 0x2328..0x2328, 0x23CF..0x23CF,
            0x23E9..0x23F3, 0x23F8..0x23FA, 0x24C2..0x24C2, 0x25AA..0x25AB, 0x25B6..0x25B6,
            0x25C0..0x25C0, 0x25FB..0x25FE, 0x2600..0x2604, 0x260E..0x260E, 0x2611..0x2611,
            0x2614..0x2615, 0x2618..0x2618, 0x261D..0x261D, 0x2620..0x2620, 0x2622..0x2623,
            0x2626..0x2626, 0x262A..0x262A, 0x262E..0x262F, 0x2638..0x263A, 0x2640..0x2640,
            0x2642..0x2642, 0x2648..0x2653, 0x265F..0x2660, 0x2663..0x2663, 0x2665..0x2666,
            0x2668..0x2668, 0x267B..0x267B, 0x267E..0x267F, 0x2692..0x2697, 0x2699..0x2699,
            0x269B..0x269C, 0x26A0..0x26A1, 0x26A7..0x26A7, 0x26AA..0x26AB, 0x26B0..0x26B1,
            0x26BD..0x26BE, 0x26C4..0x26C5, 0x26C8..0x26C8, 0x26CE..0x26CF, 0x26D1..0x26D1,
            0x26D3..0x26D4, 0x26E9..0x26EA, 0x26F0..0x26F5, 0x26F7..0x26FA, 0x26FD..0x26FD,
            0x2702..0x2702, 0x2705..0x2705, 0x2708..0x270D, 0x270F..0x270F, 0x2712..0x2712,
            0x2714..0x2714, 0x2716..0x2716, 0x271D..0x271D, 0x2721..0x2721, 0x2728..0x2728,
            0x2733..0x2734, 0x2744..0x2744, 0x2747..0x2747, 0x274C..0x274C, 0x274E..0x274E,
            0x2753..0x2755, 0x2757..0x2757, 0x2763..0x2764, 0x2795..0x2797, 0x27A1..0x27A1,
            0x27B0..0x27B0, 0x27BF..0x27BF, 0x2934..0x2935, 0x2B05..0x2B07, 0x2B1B..0x2B1C,
            0x2B50..0x2B50, 0x2B55..0x2B55,
            // By hand: ★ ☆ ♪ ✚.
            0x2605..0x2606, 0x266A..0x266A, 0x271A..0x271A,
        )
    }
}
