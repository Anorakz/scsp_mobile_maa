package com.aliothmoon.maafw.livetool

/** Reads the result header and the gauge in the fixed 640×360 Japanese Live HUD. */
internal class LiveResultVision(private val pixels: IntArray) {
    enum class Outcome { CLEAR, FAILED }

    /** Remaining LIFE in tenths of a percent. The colored fill starts at column 463. */
    fun lifePermille(): Int? {
        var filled = 0
        var gap = 0
        for (x in 463 until 463 + GAUGE_WIDTH) {
            val votes = (22..26).count { y ->
                val pixel = pixels[y * LiveVision.WIDTH + x]
                val r = pixel shr 16 and 255
                val g = pixel shr 8 and 255
                val b = pixel and 255
                (g > 135 && g - r > 65 && g - b > 20) ||
                    (r > 195 && r - g > 100 && r - b > 65)
            }
            if (votes >= 4) {
                if (x > 464 && filled == 0) return null
                filled = x - 462
                gap = 0
            } else if (++gap >= 2) {
                break
            }
        }
        // An absent fill is ambiguous on a red failure animation. The result header
        // still marks failure, and a missing gauge cannot verify a successful run.
        return if (filled == 0) null else filled * 1000 / GAUGE_WIDTH
    }

    fun outcome(): Outcome? {
        for (dy in -2..2) {
            for (dx in -2..2) {
                if (matches(CLEAR, dx, dy)) return Outcome.CLEAR
                if (matches(FAILED, dx, dy)) return Outcome.FAILED
            }
        }
        return null
    }

    private fun matches(mask: HeaderMask, dx: Int, dy: Int): Boolean {
        val positive = mask.ink.count { headerInk(it, dx, dy) }
        if (positive * 100 < mask.ink.size * 84) return false
        return mask.background.count { headerInk(it, dx, dy) } * 100 <= mask.background.size * 14
    }

    private fun headerInk(index: Int, dx: Int, dy: Int): Boolean {
        val pixel = pixels[index + dy * LiveVision.WIDTH + dx]
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        return g >= 176 && b >= 179 && (r >= 143 || g - r >= 31)
    }

    private class HeaderMask(drawing: String) {
        private val rows = drawing.trimIndent().lines()
        val ink = points('+')
        val background = points('-')

        private fun points(marker: Char): IntArray = buildList {
            rows.forEachIndexed { y, row ->
                row.forEachIndexed { x, value ->
                    if (value == marker) add((8 + y * 2) * LiveVision.WIDTH + 14 + x * 2)
                }
            }
        }.toIntArray()
    }

    private companion object {
        const val GAUGE_WIDTH = 133

        // Sampled lettering and its dark surround. A blurred result modal is ignored.
        val CLEAR = HeaderMask("""
            -----------------------------------------------------------------------------------------..
            --..------.--..------..--......----------.++.----.------......------.-------...----------..
            --++------+--.+------++--++++++--------+++++++--.+------++++++------+------.+++++--------..
            --++------+.--++----++---+------------++.----+--++------++---------++.-----.+---++-------..
            --++------+.--++----++---+-----------++---------++------++---------+++-----.+---++-------..
            --++------+.---++---+.---+-----------++---------.+------++--------++-+-----.+---++-------..
            --++------+.---++--++----+++++------.+----------.+------+++++-----+.-++----.+..++.-------..
            --++------+.----+--++----+.---------++----------.+------++-------++--.+----.+-++---------..
            --++------+-----++.+-----+----------.+.---------.+------++-------+++++++---.+-.+---------..
            --++------+.----.+++-----+-----------++---------.+------++------.+..--++---.+--++--------..
            --++------+.-----++------+-----------+++------.-.+------++------++-----++--.+---++-------..
            --+++++.--+------++------++....-------+++...++.-.++..+--++....-.+------++--.+---++-------..
            --++++++--+-------.------++++++--------.++++++--.+++++.-++++++-++-------++-.+----++------..
            -----------------------------------------------------------------------------------------..
            -----------------------------------------------------------------------------------------..
        """)

        val FAILED = HeaderMask("""
            ------------------------------------------------------------------------------------------.
            ---.------.---.-------.--......-------.....------.-------.---.-------.....---....---------.
            --.+------+.--+.-----++--++++++------.+++++.-----+------.+---+.-----.+++++.--+++++++------.
            --.+------+.--++-----+.--+.----------.+---------.+.-----.+---+.-----.+-------+-----++.----.
            --.+------+.---+.---.+---+.----------.+---------+.+-----.+---+.-----.+-------+------.+----.
            --.+------++---++---++---+.----------.+--------.+-+.----.+---+.-----.+-------+-------++---.
            --.+------++----+---+----+++++-------.++++.----+.-.+----.+---+.-----.+++++---+-------++---.
            --.+------++----++-++----+.----------.++++.----+---+----.+---+.-----.+-------+-------++---.
            --.+------++----.+-+.----+.----------.+-------+++++++---.+---+.-----.+-------+-------++---.
            --.+------++-----+++-----+.----------.+-------+----.+---.+---+.-----.+-------+-------+.---.
            --.+------++-----+++-----+.----------.+------++-----++--.+---+.-----.+------.+------++----.
            --.+....--++------+------++....------.+------+.-----.+--.+---++....-.+.....-.+...++++-----.
            --.+++++.-++------+------++++++------.+-----++-------++-.+---++++++-.++++++--++++++-------.
            ------------------------------------------------------------------------------------------.
            ------------------------------------------------------------------------------------------.
        """)
    }
}
