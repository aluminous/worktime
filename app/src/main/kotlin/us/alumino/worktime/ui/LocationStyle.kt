package us.alumino.worktime.ui

import kotlin.math.pow
import kotlin.random.Random

/**
 * Location chip styles: a colour palette and a set of monotone icons. Pure
 * Kotlin (ARGB ints, no Compose) so the repository and unit tests can use it.
 */
object LocationStyle {

    /**
     * Saturated mid-tone colours (Material 500–800) that stay readable on both
     * light and dark surfaces; each chip's text colour comes from [onColor].
     */
    val PALETTE: List<Int> = listOf(
        0xFFE53935.toInt(), // red 600
        0xFFEF6C00.toInt(), // orange 800
        0xFFFFA000.toInt(), // amber 700
        0xFF388E3C.toInt(), // green 700
        0xFF00897B.toInt(), // teal 600
        0xFF0097A7.toInt(), // cyan 700
        0xFF1E88E5.toInt(), // blue 600
        0xFF3949AB.toInt(), // indigo 600
        0xFF8E24AA.toInt(), // purple 600
        0xFFD81B60.toInt(), // pink 600
        0xFF795548.toInt(), // brown 500
        0xFF546E7A.toInt(), // blue grey 600
    )

    /**
     * Monotone symbols only. Anything with Unicode's Emoji=Yes property (☕ ✈ ★
     * ♠ ⚙ ...) is out: Android's font fallback draws those as colour emoji.
     * Written as escapes so the source never depends on how an editor renders
     * them; the comment carries the glyph and its Unicode name.
     *
     * Checked on the emulator: dropped ⏻ (tofu), ⛟ ✎ (much wider), ○ ◉ ◎ ◐ ⬡
     * ☼ ⌖ ☗ ⚘ ✠ ≡ (visibly smaller), ⛫ ♤ ♧ ♢ (thin outlines), ⛯ ⊙ ♛ (near-duplicates).
     */
    val ICONS: List<String> = listOf(
        "\u25CF", // ● BLACK CIRCLE
        "\u25A0", // ■ BLACK SQUARE
        "\u25A1", // □ WHITE SQUARE
        "\u25A3", // ▣ WHITE SQUARE CONTAINING BLACK SMALL SQUARE
        "\u25A6", // ▦ SQUARE WITH ORTHOGONAL CROSSHATCH FILL
        "\u25C6", // ◆ BLACK DIAMOND
        "\u25C7", // ◇ WHITE DIAMOND
        "\u25C8", // ◈ WHITE DIAMOND CONTAINING BLACK SMALL DIAMOND
        "\u25B2", // ▲ BLACK UP-POINTING TRIANGLE
        "\u25B3", // △ WHITE UP-POINTING TRIANGLE
        "\u25BC", // ▼ BLACK DOWN-POINTING TRIANGLE
        "\u25BD", // ▽ WHITE DOWN-POINTING TRIANGLE
        "\u2B22", // ⬢ BLACK HEXAGON
        "\u2B1F", // ⬟ BLACK PENTAGON
        "\u2302", // ⌂ HOUSE
        "\u2318", // ⌘ PLACE OF INTEREST SIGN
        "\u232C", // ⌬ BENZENE RING
        "\u2691", // ⚑ BLACK FLAG
        "\u2690", // ⚐ WHITE FLAG
        "\u2609", // ☉ SUN
        "\u263E", // ☾ LAST QUARTER MOON
        "\u265C", // ♜ BLACK CHESS ROOK
        "\u265E", // ♞ BLACK CHESS KNIGHT
        "\u2661", // ♡ WHITE HEART SUIT
        "\u2630", // ☰ TRIGRAM FOR HEAVEN
        "\u2726", // ✦ BLACK FOUR POINTED STAR
        "\u2727", // ✧ WHITE FOUR POINTED STAR
        "\u2756", // ❖ BLACK DIAMOND MINUS WHITE X
        "\u2731", // ✱ HEAVY ASTERISK
        "\u273F", // ✿ BLACK FLORETTE
        "\u272A", // ✪ CIRCLED WHITE STAR
        "\u27A4", // ➤ BLACK RIGHTWARDS ARROWHEAD
        "\u2295", // ⊕ CIRCLED PLUS
        "\u2297", // ⊗ CIRCLED TIMES
        "\u229E", // ⊞ SQUARED PLUS
    )

    /** Icon for new and migrated locations. */
    val DEFAULT_ICON: String = ICONS[0]

    /** A random palette colour, preferring ones not in [used] (so new locations stand apart). */
    fun randomColor(used: Collection<Int>, random: Random = Random.Default): Int {
        val fresh = PALETTE.filter { it !in used }
        return (fresh.ifEmpty { PALETTE }).random(random)
    }

    /** Black or white (ARGB), whichever contrasts more with [argb]. */
    fun onColor(argb: Int): Int {
        val l = luminance(argb)
        return if (contrast(l, 0.0) >= contrast(l, 1.0)) BLACK else WHITE
    }

    /** WCAG contrast ratio between two colours (1..21). */
    fun contrast(a: Int, b: Int): Double = contrast(luminance(a), luminance(b))

    /** WCAG relative luminance of an sRGB colour (alpha ignored). */
    fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun contrast(la: Double, lb: Double): Double =
        (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)

    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()
}
