package com.aliothmoon.maafw.livetool

import kotlin.math.roundToInt

/** JVM regression test. Compile together with LiveVision.kt and LivePlayer.kt. */
private class ChordReplay() : LiveTouch {
    val presses = mutableListOf<Int>()
    val moves = mutableListOf<Int>()
    val trails = mutableMapOf<Int, MutableList<Int>>()
    val releases = mutableListOf<Int>()
    private val pixels = IntArray(640 * 360)
    private val vision = LiveVision(pixels)
    private val player = LivePlayer(vision, this)

    override fun down(contact: Int, x: Int): Boolean = presses.add(x)
    override fun move(contact: Int, x: Int) {
        moves.add(x)
        trails.getOrPut(contact) { mutableListOf() }.add(x)
    }
    override fun up(contact: Int, x: Int) { releases.add(x) }

    fun frame(time: Long, vararg rows: Pair<Int, Int>, diagonal: Boolean = false, left: Boolean = false) {
        pixels.fill(0)
        for ((lane, y) in rows) {
            val scale = 1.0 / LiveVision.depth(y.toDouble())
            val x = 320 + (lane * scale / 12).roundToInt()
            val radius = (scale / 4).roundToInt() - 2
            for (row in y - 1..y + 5) pixels.fill(if (left) 0xfaaacd else 0x9cec99, row * 640 + x - radius, row * 640 + x + radius)
        }
        val notes = vision.notes()
        check(notes.size == rows.size)
        check(notes.all { it.staircase == diagonal })
        player.frame(time)
    }

    fun tapered(left: Boolean) {
        val sign = if (left) -1 else 1
        for ((lane, cells) in listOf(-9 to 3, 5 to 7)) {
            val scale = 1.0 / LiveVision.depth(193.0)
            val x = 320 + (sign * lane * scale / 12).roundToInt()
            val radius = (scale * cells / 12).roundToInt() - 2
            for (row in 192..198) pixels.fill(if (left) 0xfaaacd else 0x9cec99, row * 640 + x - radius, row * 640 + x + radius)
        }
        val notes = vision.notes()
        check(notes.none { it.staircase })
        player.master = true
        val normalized = vision.notes()
        check(normalized.size == 2 && normalized.all { it.staircase && it.width == 0.5 }) { normalized }
        check(normalized.map { (it.lane * sign * 12).roundToInt() }.sorted() == listOf(-9, 1))
    }

    fun lateRibbon(attached: Boolean) {
        player.master = true
        calibrate()
        for ((i, y) in listOf(142, 165, 197, 240).withIndex()) {
            pixels.fill(0)
            if (attached && i >= 2) {
                for (row in 100 until y - 1) {
                    val radius = (0.5 / LiveVision.depth(row.toDouble())).roundToInt()
                    pixels.fill(0x8651d6, row * 640 + 320 - radius, row * 640 + 320 + radius)
                }
            }
            val radius = (0.5 / LiveVision.depth(y.toDouble())).roundToInt() - 2
            for (row in y - 1..y + 5) pixels.fill(0x9cec99, row * 640 + 320 - radius, row * 640 + 320 + radius)
            val time = 1301L + i * 16
            player.frame(time)
            for (t in time until time + 16) player.advance(t)
        }
        for (t in 1365L..1440L) player.advance(t)
        check(presses.size == 1 && releases.size == (if (attached) 0 else 1)) { player.summary() }
        player.reset()
        check(releases.size == 1)
    }

    fun crossing(continued: Boolean, overlap: Boolean = false, heldEnd: Boolean = false, detached: Boolean = false) {
        player.masterLevel31 = overlap || heldEnd
        player.master = true
        calibrate()
        fun stripe(y: Int, lane: Double, colour: Int) {
            val edge = 1.0 / LiveVision.depth(y.toDouble())
            val x = 320 + (lane * edge).roundToInt()
            val radius = (edge / 4).roundToInt() - 2
            pixels.fill(colour, 640 * y + x - radius, 640 * y + x + radius)
        }
        for (phase in (if (detached) 1 else 0)..1) {
            val start = 1301L + phase * 160
            for ((i, y) in listOf(142, 165, 197, 240).withIndex()) {
                pixels.fill(0)
                for (sign in listOf(-1, 1)) {
                    val lane = sign * 0.75
                    val colour = if (sign < 0) 0x9cec99 else 0xfaaacd
                    for (row in (if (phase == 0) 100..y - 2 else if (overlap) 100..299 else y + 6..299)) stripe(row, lane, 0x8651d6)
                    for (row in y - 1..y + 5) stripe(row, lane, if (overlap && phase == 1) 0xe6ceff else colour)
                    if (phase == 1 && continued && i == 3) {
                        for (row in 196..202) stripe(row, sign * 7.0 / 12, colour)
                    }
                }
                val time = start + i * 16
                player.frame(time)
                for (t in time until time + 16) player.advance(t)
            }
            for (t in start + 64 until start + 160) {
                player.advance(t)
                if (heldEnd && phase == 1 && t == start + 64) {
                    check(releases.isEmpty() && "heldFlicks=2" in player.summary()) { player.summary() }
                }
            }
        }
        pixels.fill(0)
        player.frame(1621L)
        for (t in 1621L..1810L) player.advance(t)
        if (overlap) {
            check(presses.size == 4 && releases.size == 2) { player.summary() }
            player.reset()
            check(releases.size == 4)
            return
        }
        check(presses.size == 2 && releases.size == 2) { player.summary() }
        check(trails.values.count { trail -> trail.max() - trail.min() > 280 } == if (continued) 2 else 0) {
            player.summary() + trails
        }
    }

    fun narrowRun(sign: Int, outer: Boolean) {
        player.master = true
        player.masterLevel31 = true
        calibrate()
        val lane = sign * (if (outer) -5.0 else -2.0) / 6
        val other = sign * (if (outer) 0.75 else -0.75)
        for ((i, y) in listOf(142, 165, 197, 240).withIndex()) {
            pixels.fill(0)
            fun stripe(row: Int, at: Double, width: Double, color: Int) {
                val edge = 1.0 / LiveVision.depth(row.toDouble())
                val x = row * 640 + 320 + (at * edge).roundToInt()
                val radius = (width * edge / 2).roundToInt() - 2
                pixels.fill(color, x - radius, x + radius)
            }
            for (row in 95..y - 2) stripe(row, other, 0.5, 0x8651d6)
            for (row in y - 1..y + 5) {
                stripe(row, other, 0.5, 0xe6ceff)
                stripe(row, lane, 1.0 / 3, if (sign == 1) 0x9cec99 else 0xfaaacd)
            }
            val time = 1301L + i * 16
            player.frame(time)
            for (t in time until time + 16) player.advance(t)
        }
        for (t in 1365L..1550L) player.advance(t)
        check(presses.size == 2 && releases.size == 1) { player.summary() }
        check(trails.values.any { (it.last() - it.first()) * sign > 240 }) { player.summary() + trails }
        player.reset()
        check(releases.size == 2)
    }

    fun stackedTail(sign: Int) {
        player.master = true
        player.masterLevel31 = true
        vision.followWideHeadTransitions = true
        calibrate()
        for (phase in 0..2) {
            val start = 1301L + phase * 160
            for ((i, y) in listOf(142, 165, 197, 240).withIndex()) {
                pixels.fill(0)
                fun stripe(row: Int, color: Int) {
                    val scale = 1 / LiveVision.depth(row.toDouble())
                    val centre = row * 640 + 320 + (sign * scale * 0.75).roundToInt()
                    val radius = (scale / 4).roundToInt() - 2
                    pixels.fill(color, centre - radius, centre + radius)
                }
                for (row in (if (phase < 2) 100..y - 2 else y + 6..299)) stripe(row, 0x8651d6)
                for (row in y - 1..y + 5) stripe(row, 0xe6ceff)
                val time = start + i * 16
                player.frame(time)
                for (t in time until time + 16) player.advance(t)
            }
            for (t in start + 64 until start + 160) player.advance(t)
        }
        check(presses.size == 2 && releases.size == 2 && "duplicateTails=1" in player.summary()) { player.summary() }
    }

    fun mixedChord(high: Boolean, shift: Int) {
        player.masterLevel31 = high
        calibrate()
        pixels.fill(0)
        for (sign in listOf(-1, 1)) {
            val y = 190 + if (sign > 0) shift else 0
            val edge = 1.0 / LiveVision.depth(y.toDouble())
            val x = 320 + (sign * edge * 0.75).roundToInt()
            val radius = (edge / 4).roundToInt() - 2
            for (row in y - 1..y + 5) pixels.fill(if (sign < 0) 0x9cec99 else 0xfaaacd,
                row * 640 + x - radius, row * 640 + x + radius)
        }
        player.frame(1301)
        finish()
        val expected = if (high && shift == 0) 2 else 0
        check(presses.size == expected && releases.size == expected) { player.summary() }
    }

    fun masterSteps(left: Boolean) {
        player.master = true
        calibrate()
        val sign = if (left) -1 else 1
        frame(1301, -9 * sign to 220, sign to 220, -7 * sign to 168, 3 * sign to 168,
            diagonal = true, left = left)
        for (t in 1301L..1490L) player.advance(t)
        check(presses.size == 2 && releases.size == 2)
        check(trails.size == 2 && trails.values.all { it.size == 2 && (it[1] - it[0]) * sign > 0 })
    }

    fun calibrate() {
        frame(1000, -5 to 145)
        frame(1016, -5 to 164)
        frame(1032, -5 to 188)
        frame(1300)
    }

    fun finish() { for (t in 1301L..1440L) player.advance(t) }
}

private fun adjacentRibbonReplay() {
    val pixels = IntArray(640 * 360)
    val vision = LiveVision(pixels)
    for (y in listOf(240, 248)) {
        pixels.fill(0x603a99, y * 640 + 160, y * 640 + 364)
        pixels.fill(0x8651d6, y * 640 + 369, y * 640 + 472)
        val paths = vision.adjacentRibbons(240)
        if (y == 240) check(paths == null)
        else check(paths != null && paths.first in -0.31..-0.24 && paths.second in 0.43..0.52)
    }
    pixels.fill(0x603a99)
    check(vision.adjacentRibbons(240) == null)
}

private fun rainbowReplay() {
    val pixels = IntArray(640 * 360)
    val vision = LiveVision(pixels)
    vision.normalizeMasterPairs = true
    val colours = intArrayOf(0xf7fb5d, 0x81fe93, 0x66fbfc, 0xb696fe, 0xf776fb)
    for (row in 141..150) {
        val edge = (1 / LiveVision.depth(row.toDouble())).roundToInt()
        for (i in colours.indices) {
            val start = row * 640 + 320 - edge
            pixels.fill(colours[i], start + 2 * edge * i / 5, start + 2 * edge * (i + 1) / 5)
        }
    }
    val skill = vision.notes().single()
    check(skill.kind == LiveNoteKind.SKILL && skill.lane == 0.0 && skill.width > 1.95)
    for (row in 141..150) pixels.fill(0, row * 640 + 310, row * 640 + 330)
    check(vision.notes().none { it.width > 1.95 })
}

fun main() {
    rainbowReplay()
    ChordReplay().mixedChord(true, 0)
    ChordReplay().mixedChord(true, 12)
    ChordReplay().mixedChord(false, 0)
    for (sign in listOf(-1, 1)) ChordReplay().stackedTail(sign)
    for (sign in listOf(-1, 1)) for (outer in listOf(false, true)) ChordReplay().narrowRun(sign, outer)
    ChordReplay().crossing(false)
    ChordReplay().crossing(true)
    ChordReplay().crossing(true, detached = true)
    ChordReplay().crossing(false, detached = true)
    ChordReplay().crossing(false, overlap = true)
    ChordReplay().crossing(false, heldEnd = true)
    adjacentRibbonReplay()
    ChordReplay().masterSteps(true)
    ChordReplay().masterSteps(false)
    ChordReplay().tapered(false)
    ChordReplay().tapered(true)
    ChordReplay().lateRibbon(true)
    ChordReplay().lateRibbon(false)
    val faded = IntArray(640 * 360)
    val probe = LiveVision(faded)
    faded.fill(0x1d112e, 265 * 640 + 206, 265 * 640 + 430)
    check(probe.fadedRibbons().isEmpty())
    faded.fill(0x1d112e, 254 * 640 + 210, 254 * 640 + 426)
    check(probe.fadedRibbons().single().first in -0.03..0.03)
    val diagonal = ChordReplay()
    diagonal.calibrate()
    diagonal.frame(1301, -9 to 220, 1 to 220, -7 to 168, 3 to 168, diagonal = true)
    diagonal.finish()
    check(diagonal.presses.size == 2 && diagonal.moves.size == 4 && diagonal.releases.size == 2)
    check(diagonal.trails.size == 2 && diagonal.trails.values.all { trail ->
        trail.size == 2 && trail.zipWithNext().all { (a, b) -> b > a }
    })
    val mirrored = ChordReplay()
    mirrored.calibrate()
    mirrored.frame(1301, 9 to 220, -1 to 220, 7 to 168, -3 to 168, diagonal = true, left = true)
    mirrored.finish()
    check(mirrored.presses.size == 2 && mirrored.releases.size == 2)
    check(mirrored.trails.size == 2 && mirrored.trails.values.all { trail ->
        trail.size == 2 && trail.zipWithNext().all { (a, b) -> b < a }
    })
    val ordinary = ChordReplay()
    ordinary.frame(1301, 1 to 221, 5 to 172, 9 to 139)
    val opposite = ChordReplay()
    opposite.frame(1301, -7 to 220, 3 to 220, -9 to 168, 1 to 168)
    val pair = ChordReplay()
    pair.calibrate()
    pair.frame(1301, -5 to 203, 5 to 203)
    pair.finish()
    check(pair.presses.size == 2 && pair.moves.size == 2 && pair.releases.size == 2)
    check(pair.moves.zip(pair.presses).all { (end, start) -> end > start })
    val staggered = ChordReplay()
    staggered.calibrate()
    staggered.frame(1301, -5 to 203, 5 to 217)
    staggered.finish()
    check(staggered.presses.isEmpty())
    val cold = ChordReplay()
    cold.frame(1301, -5 to 203, 5 to 203)
    cold.finish()
    check(cold.presses.isEmpty())
    val repeated = ChordReplay()
    repeated.calibrate()
    repeated.frame(1301, -5 to 173)
    repeated.frame(1317, -5 to 173)
    repeated.frame(1319, -5 to 202)
    repeated.finish()
    check(repeated.presses.size == 1 && repeated.moves.size == 1 && repeated.releases.size == 1) {
        "Repeated capture broke the flick track: ${repeated.presses}"
    }
    println("Chord replay passed")
}
