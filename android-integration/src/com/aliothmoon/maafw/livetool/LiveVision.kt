package com.aliothmoon.maafw.livetool

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class LiveNoteKind(val flick: Int = 0) {
    TAP, ACCENT, SKILL, HOLD, LEFT(-1), RIGHT(1);

    val isTap: Boolean get() = this == TAP || this == ACCENT || this == SKILL
}

internal data class LiveNote(
    val kind: LiveNoteKind,
    val lane: Double,
    val y: Double,
    val hasRibbon: Boolean,
    val hasRibbonBelow: Boolean,
    val width: Double,
    val staircase: Boolean = false,
    val clearTail: Boolean = false,
)

/** Samples the default note skin in the perspective lane used by the Japanese mobile Live HUD. */
internal class LiveVision(private val pixels: IntArray) {
    private data class Band(val kind: LiveNoteKind, var left: Int, var right: Int, val top: Int, var bottom: Int)
    private data class RibbonMatch(val lane: Double, val cost: Double, val width: Double)
    private val bands = ArrayList<Band>()
    private var backdrop: IntArray? = null
    private var backdropSamples = 0
    private var backdropMismatch = 0
    private var useBackdrop = false
    var normalizeMasterPairs = false
    var followWideHeadTransitions = false

    fun hasPauseButton(): Boolean {
        val pause = (15..21 step 2).count { y ->
            val left = luminance(609, y)
            val right = luminance(614, y)
            min(left, right) > 192 && min(left, right) - luminance(611, y) > 47
        } >= 3
        return pause
    }

    fun hasLiveHud(): Boolean {
        if (!hasPauseButton()) return false
        // LIFE remains white when a skill changes the SCORE label to gold.
        return luminance(465, 16) > 208 && luminance(484, 10) > 208
    }

    fun notes(): List<LiveNote> {
        updateBackdrop()
        bands.clear()
        for (y in 114..302) {
            val edge = halfWidth(y.toDouble()).toInt()
            val minWidth = max(12, edge / 10)
            val end = 320 + edge - 1
            var x = 320 - edge + 1
            while (x < end) {
                val kind = noteColor(pixels[y * WIDTH + x])
                val left = x++
                if (kind == null) continue
                var right = x
                while (x < end && x - right <= 3) {
                    val pixel = pixels[y * WIDTH + x]
                    if (noteColor(pixel) == kind) right = x + 1
                    else if (x == right && kind.isTap && (pixel shr 8 and 255) < 110 && (pixel and 255) < 150) break
                    x++
                }
                x = right
                val span = right - left
                if (span < minWidth) continue
                val previous = bands.lastOrNull {
                    if (it.kind != kind || y - it.bottom !in 1..3) return@lastOrNull false
                    val previousSpan = it.right - it.left
                    val similarRun = abs(it.left + it.right - left - right) < span / 3 + 6 &&
                        abs(previousSpan - span) < max(7, span / 4)
                    // The next flick can cover part of this cap while leaving one edge
                    // visible. Keep the full width from its unobscured rows.
                    val sharedFlickEdge = kind.flick != 0 && y == it.bottom + 1 &&
                        min(abs(it.left - left), abs(it.right - right)) <= 3 &&
                        min(previousSpan, span) * 2 >= max(previousSpan, span) && y - it.top < 20
                    similarRun || sharedFlickEdge
                }
                if (previous == null) {
                    bands.add(Band(kind, left, right, y, y))
                } else {
                    previous.bottom = y
                    previous.left = min(previous.left, left)
                    previous.right = max(previous.right, right)
                }
            }
        }
        if (normalizeMasterPairs && bands.any { it.kind == LiveNoteKind.SKILL || it.kind == LiveNoteKind.ACCENT }) {
            mergeRainbowBands()
        }
        val notes = bands.mapNotNull { band ->
            val height = band.bottom - band.top + 1
            if (height < max(3, (band.top - 120) / 32) || height > 23) return@mapNotNull null
            val x = (band.left + band.right) / 2.0
            // The saturated bottom half of a cyan cap sits a few pixels below its centre.
            val y = (band.top + band.bottom) / 2.0 - if (band.kind == LiveNoteKind.TAP) 3 else 2
            val lane = laneOf(x, y)
            if (!matchesLaneEdges(band, y)) return@mapNotNull null
            if (band.kind == LiveNoteKind.TAP && !hasCyanCap(band)) return@mapNotNull null
            val kind = if (band.kind == LiveNoteKind.ACCENT && hasWarmGradient(band)) LiveNoteKind.SKILL else band.kind
            val width = (band.right - band.left + 4) / halfWidth(y)
            val isFlick = kind.flick != 0
            val ribbonBelow = hasAttachedRibbon(lane, width, band.bottom, 1, allowFaded = isFlick) ||
                kind == LiveNoteKind.HOLD && findRibbon(lane, band.bottom + 5, 0.12, width)
                    ?.let { it.cost <= 0.28 } == true
            val ribbon = when {
                // A tap can sit in front of a live slide. A ribbon on both sides of its cap
                // belongs to that slide, so the tap needs its own short contact.
                kind.isTap -> !ribbonBelow && hasAttachedRibbon(lane, width, band.top, -1)
                // An attached flick can sit inside a continuous slide. Require the
                // strip to join the cap on both sides before keeping the contact.
                isFlick && ribbonBelow -> ribbonContinuesAfterFlick(lane, width, band.top)
                else -> findRibbon(lane, band.top - 6, 0.15, 0.0) != null
            }
            // On a short hold the cap outline itself can look purple.
            // Check further up the road for a gap before the next head.
            val clearTail = followWideHeadTransitions && kind == LiveNoteKind.HOLD && ribbonBelow &&
                width in 0.40..0.55 && (12..20 step 8).all { distance ->
                    val row = band.top - distance
                    val edge = halfWidth(row.toDouble())
                    (-2..2).count { i ->
                        val c = pixels[row * WIDTH + (320 + (lane + i * width * 0.17) * edge).toInt()]
                        (c and 255) < 35 && (c shr 8 and 255) < 35 && (c shr 16 and 255) < 35
                    } >= 4
                }
            LiveNote(kind, lane, y, ribbon, ribbonBelow, width, clearTail = clearTail)
        }
        if (notes.count { it.kind.flick != 0 } < 2) return notes
        val recovered = recoverFlickPairs(notes)
        if (!normalizeMasterPairs || followWideHeadTransitions || recovered.none { it.kind.flick != 0 && it.width in 0.94..1.25 }) return recovered
        return normalizeWidePairs(recovered)
    }

    // In a tapering pair the outside edge stays fixed and the inside
    // three cells move one lane at a time. The narrow partner confirms
    // which end of the wide cap to use. Never emit both for the same row.
    private fun normalizeWidePairs(notes: List<LiveNote>): List<LiveNote> {
        val result = notes.toMutableList()
        for (wide in notes) {
            val dir = wide.kind.flick
            if (dir == 0 || wide.width !in 0.94..1.25 || abs(wide.lane * dir + wide.width / 2 - 1.0) > 0.07) continue
            val step = if (wide.width > 1.09) 0 else 1
            val inner = dir * (1 + step * 2) / 12.0
            val outer = dir * (-9 + step * 2) / 12.0
            val partner = notes.firstOrNull {
                it.kind == wide.kind && it.width in 0.40..0.56 && abs(it.y - wide.y) < 9 && abs(it.lane - outer) < 0.05
            } ?: continue
            result.removeAll { it.kind == wide.kind && abs(it.y - wide.y) < 12 &&
                (abs(it.lane - outer) < 0.24 || (it.lane - inner) * dir >= -0.25) }
            result.add(partner.copy(lane = outer, width = 0.5, staircase = true))
            result.add(wide.copy(lane = inner, y = partner.y, width = 0.5, staircase = true))
        }
        return result
    }

    // In a staircase, chevrons from the lower row cover the caps above.
    // Check the fill on both three-cell caps before accepting a row. The
    // five-cell separation and the one-cell diagonal must agree across rows.
    private fun recoverFlickPairs(notes: List<LiveNote>): List<LiveNote> {
        data class PairRow(val step: Int, val y: Int)
        for (kind in listOf(LiveNoteKind.LEFT, LiveNoteKind.RIGHT)) {
            val flicks = notes.filter { it.kind == kind }
            if (flicks.size < 2 || flicks.none { it.width in 0.38..0.56 }) continue
            val rows = ArrayList<PairRow>()
            for (step in 0..4) {
                val lane = (step * 2 - 9) / 12.0
                var best = 0
                var centre = 0
                var previous = 0
                for (y in 110..295) {
                    val edge = halfWidth(y.toDouble())
                    fun fill(at: Double): Int {
                        var hits = 0
                        for (i in -7..7) {
                            if (abs(i) == 6) continue
                            val pixel = pixels[y * WIDTH + (320 + (at + i * 0.043) * edge).toInt()]
                            val r = pixel shr 16 and 255
                            val g = pixel shr 8 and 255
                            val b = pixel and 255
                            if (if (kind == LiveNoteKind.RIGHT)
                                g >= 224 && r >= 82 && g - r >= 30 && g - b >= 17 && b >= 144
                            else r >= 227 && g >= 146 && r - g >= 27 && b - g in 7..43 && r - b >= 12
                            ) hits += if (abs(i) == 7) -4 else 1
                        }
                        return hits
                    }
                    val first = fill(lane)
                    val second = if (first >= 5) fill(lane + 10.0 / 12) else 0
                    val score = if (second >= 5) first + second else 0
                    if (previous > 0 && score > 0 && previous + score > best) {
                        best = previous + score
                        centre = y
                    }
                    previous = score
                }
                if (best >= 25) rows.add(PairRow(step, centre))
            }
            val confirmed = rows.filter { row ->
                rows.any { other ->
                    val delta = (other.step - row.step) * kind.flick
                    abs(delta) == 1 && (row.y - other.y) * delta in 13..88
                }
            }
            if (confirmed.size < 2) continue
            val result = notes.filterNot { n ->
                (n.kind == kind || n.kind.isTap) && confirmed.any { row ->
                    val lane = (row.step * 2 - 9) / 12.0
                    abs(row.y - n.y) < 14 && min(abs(n.lane - lane), abs(n.lane - lane - 10.0 / 12)) < 0.26
                }
            }.toMutableList()
            for ((step, y) in confirmed) for (side in 0..1) {
                val lane = (step * 2 - 9 + side * 10) / 12.0
                val original = flicks.firstOrNull { abs(it.y - y) < 12 && abs(it.lane - lane) < 0.06 && it.width >= 0.38 }
                val last = if (kind == LiveNoteKind.RIGHT) step == 4 else step == 0
                val ribbon = original?.hasRibbon == true || last && ribbonContinuesAfterFlick(lane, 0.5, y - 5)
                result.add(LiveNote(kind, lane, y - 1.0, ribbon, original?.hasRibbonBelow == true, 0.5, true))
            }
            return result
        }
        return notes
    }

    private fun hasAttachedRibbon(
        lane: Double, width: Double, capEdge: Int, direction: Int, allowFaded: Boolean = false,
    ): Boolean {
        // Accent and skill caps can start a hold. Check continuity across the join so a
        // colored tap can still pass separately in front of an adjacent ribbon.
        for (distance in 7..13 step 6) {
            val row = capEdge + direction * distance
            val edge = halfWidth(row.toDouble())
            val centre = 320 + lane * edge
            var hits = 0
            for (part in -2..2) {
                val x = (centre + part * width * edge / 7).toInt()
                if (ribbonColor(row * WIDTH + x, direction > 0, allowFaded)) hits++
            }
            if (hits < 4) return false
        }
        return true
    }

    private fun ribbonContinuesAfterFlick(lane: Double, width: Double, capTop: Int): Boolean {
        if (hasAttachedRibbon(lane, width, capTop, -1, allowFaded = true)) return true
        // The arrows themselves can cover the fill above a flick. Check two rows
        // beyond them for a strip that still aligns with the same cap.
        val offset = (halfWidth(capTop.toDouble()) * 0.34).toInt()
        if (capTop - offset < 14) return false
        return (0..5 step 5).all { distance ->
            findRibbon(lane, capTop - offset - distance, 0.26, width, follow = true)?.let { it.cost <= 0.46 } == true
        }
    }

    // A rainbow cap spans the road but the ordinary colour classifier
    // can split it into narrow flicks. Require the ordered gradient on
    // several rows and only replace bands overlapping that cap.
    private fun mergeRainbowBands() {
        val seed = bands.firstOrNull { band ->
            (band.kind == LiveNoteKind.SKILL || band.kind == LiveNoteKind.ACCENT) &&
                rainbowRow((band.top + band.bottom) / 2)
        } ?: return
        var top = (seed.top + seed.bottom) / 2
        var bottom = top
        while (top > 114 && rainbowRow(top - 1)) top--
        while (bottom < 302 && rainbowRow(bottom + 1)) bottom++
        if (bottom - top !in 2..22) return
        val edge = halfWidth((top + bottom) / 2.0 - 2).toInt() - 2
        bands.removeAll { (it.top + it.bottom) / 2 in top - 3..bottom + 3 }
        bands.add(Band(LiveNoteKind.SKILL, 320 - edge, 320 + edge, top, bottom))
    }

    private fun rainbowRow(y: Int): Boolean {
        val centre = y * WIDTH + 320
        val edge = halfWidth(y.toDouble())
        val cyan = pixels[centre]
        if ((cyan shr 16 and 255) > 155 || (cyan shr 8 and 255) < 170 || (cyan and 255) < 182) return false
        val yellow = pixels[centre - (edge * 0.83).toInt()]
        val green = pixels[centre - (edge * 0.42).toInt()]
        val violet = pixels[centre + (edge * 0.42).toInt()]
        val pink = pixels[centre + (edge * 0.83).toInt()]
        return (yellow shr 16 and 255) > 170 && (yellow shr 8 and 255) > 166 && (yellow and 255) < 152 &&
            (green shr 8 and 255) > 207 && (green shr 16 and 255) < 190 &&
            (violet and 255) > 210 && (violet shr 8 and 255) < 214 &&
            (pink shr 16 and 255) > 191 && (pink shr 8 and 255) < 167 && (pink and 255) > 172
    }

    private fun hasCyanCap(band: Band): Boolean {
        val span = band.right - band.left
        val row = (band.top + band.bottom) / 2
        val first = pixels[row * WIDTH + band.left + span / 5]
        // The bright edge can blend with skill effects. The fill on a tap cap is still
        // horizontally uniform, unlike the particles that overlap the road.
        val uniform = (2..4).all { i ->
            val pixel = pixels[row * WIDTH + band.left + span * i / 5]
            abs((first shr 16 and 255) - (pixel shr 16 and 255)) <= 13 &&
                abs((first shr 8 and 255) - (pixel shr 8 and 255)) <= 12 && abs((first and 255) - (pixel and 255)) <= 12
        }
        return (1..4).count { i ->
            val x = band.left + span * i / 5
            val inner = luminance(x, row)
            val top = max(luminance(x, band.top - 2), luminance(x, band.top - 4))
            val below = min(luminance(x, band.bottom + 2), luminance(x, band.bottom + 4))
            (uniform || top >= inner + 12) && below <= inner - 17
        } >= 2
    }

    private fun hasWarmGradient(band: Band): Boolean {
        val span = band.right - band.left
        val row = (band.top + band.bottom) / 2 * WIDTH
        val leftGreen = pixels[row + band.left + span / 5] shr 8 and 255
        val rightGreen = pixels[row + band.right - span / 5] shr 8 and 255
        return rightGreen - leftGreen >= 29
    }

    // Two adjacent paths sometimes have no black gap. On the lightweight
    // skin, require both fill colours and the same ordering on nearby rows.
    fun adjacentRibbons(y: Int): Pair<Double, Double>? {
        fun rowAt(row: Int): Pair<Double, Double>? {
            val edge = halfWidth(row.toDouble())
            var low = WIDTH
            var high = -1
            var brightLow = WIDTH
            var brightHigh = -1
            var dim = 0
            var bright = 0
            for (x in 320 - edge.toInt()..320 + edge.toInt() step 3) {
                val c = pixels[row * WIDTH + x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (r in 89..107 && g in 52..68 && b in 146..164) {
                    low = min(low, x)
                    high = x
                    dim++
                } else if (r in 125..144 && g in 73..92 && b in 204..227) {
                    brightLow = min(brightLow, x)
                    brightHigh = x
                    bright++
                }
            }
            if (dim * 3 < edge * 0.56 || bright * 3 < edge * 0.29) return null
            if ((high - low) / edge !in 0.68..1.09 || (brightHigh - brightLow) / edge !in 0.30..0.56) return null
            val gap = max(low, brightLow) - min(high, brightHigh)
            if (gap !in 1..(edge * 0.15).toInt()) return null
            return laneOf((low + high) * 0.5, row.toDouble()) to
                laneOf((brightLow + brightHigh) * 0.5, row.toDouble())
        }
        val a = rowAt(y) ?: return null
        for (offset in intArrayOf(8, -8)) {
            val b = rowAt(y + offset) ?: continue
            if (abs(a.first - b.first) < 0.12 && abs(a.second - b.second) < 0.12) {
                return min(a.first, a.second) to max(a.first, a.second)
            }
        }
        return null
    }

    fun followRibbon(lane: Double, y: Int, anchorRow: Int, width: Double): Double? {
        if (followWideHeadTransitions && width >= 0.90) {
            narrowRibbonAfterWideHead(lane, y, width)?.let { return it }
        }
        // The last touch lines up with an older point on the same ribbon. Trace toward
        // the current timing row so sharp bends can move farther than one local probe.
        var tracedLane = lane
        var row = anchorRow
        while (row > y + 4) {
            val link = findRibbon(tracedLane, row, 0.12, width, follow = true) ?: break
            if (link.cost > 0.34) break
            tracedLane = link.lane
            row -= 5
        }
        if (row <= y + 4) {
            val atJudgement = findRibbon(tracedLane, y, 0.16, width, follow = true)
            if (atJudgement != null && atJudgement.cost <= 0.38) return atJudgement.lane
        }

        var best: RibbonMatch? = null
        // A bright background or judgement text can interrupt the purple fill in one row.
        // A width-consistent sample just above or below it keeps the same touch on the ribbon.
        for (offset in -16..16 step 8) {
            val row = (y + offset).coerceIn(218, 289)
            val match = findRibbon(lane, row, 0.25, width, follow = true) ?: continue
            val cost = match.cost + abs(row - y) * 0.012
            if (best == null || cost < best.cost) best = match.copy(cost = cost)
        }
        return best?.lane
    }

    // The lightweight skin dims an interrupted hold. Ignore the HUD and
    // require a continuous strip on two rows before restoring a contact.
    fun fadedRibbons(): List<Pair<Double, Double>> {
        fun faded(x: Int, y: Int): Boolean {
            val c = pixels[y * WIDTH + x]
            return (c shr 16 and 255) in 26..34 && (c shr 8 and 255) in 14..22 && (c and 255) in 42..52
        }
        val spans = ArrayList<Pair<Double, Double>>(2)
        val y = 265
        val edge = halfWidth(y.toDouble())
        val limit = 320 + edge.toInt()
        var x = 320 - edge.toInt()
        while (x < limit) {
            if (!faded(x, y)) { x += 3; continue }
            val start = x
            while (x < limit && faded(x, y)) x += 3
            val width = (x - start) / edge
            if (width !in 0.24..1.14) continue
            val lane = laneOf((start + x) * 0.5, y.toDouble())
            if ((-2..2).all { faded((320 + (lane + it * width * 0.13) * halfWidth(254.0)).toInt(), 254) }) {
                spans.add(lane to width)
            }
        }
        return spans
    }

    fun hasHeldRibbon(lane: Double, y: Int): Boolean {
        // The lightweight Live skin uses this brighter purple for an active hold.
        return (y - 6..y + 6 step 6).all { row ->
            val x = (320 + lane * halfWidth(row.toDouble())).toInt()
            (x - 5..x + 5 step 5).count { column ->
                val pixel = pixels[row * WIDTH + column]
                val r = pixel shr 16 and 255
                val g = pixel shr 8 and 255
                val b = pixel and 255
                r in 122..152 && g in 71..105 && b in 200..243
            } >= 2
        }
    }

    private fun narrowRibbonAfterWideHead(lane: Double, y: Int, width: Double): Double? {
        // Confirm the narrowing on nearby rows before moving off the wide
        // head. A single row may be partly covered by a judgment label.
        val centre = findRibbon(lane, y, 0.46, width, follow = true, keepInside = true) ?: return null
        if (centre.width !in 0.20..width * 0.70) return null
        for (offset in -8..8 step 16) {
            val adjacent = findRibbon(centre.lane, y + offset, 0.23, width, follow = true, keepInside = true) ?: return null
            if (abs(adjacent.width - centre.width) > 0.16 || abs(adjacent.lane - centre.lane) > 0.16) return null
        }
        return centre.lane
    }

    private fun findRibbon(
        lane: Double, y: Int, tolerance: Double, expectedWidth: Double, follow: Boolean = false, keepInside: Boolean = false,
    ): RibbonMatch? {
        val edge = halfWidth(y.toDouble())
        val start = (320 + (lane - tolerance).coerceAtLeast(-1.0) * edge).toInt()
        val end = (320 + (lane + tolerance).coerceAtMost(1.0) * edge).toInt()
        var best: RibbonMatch? = null
        fun consider(left: Int, right: Int) {
            if (right < start || left > end || right - left <= edge / 9) return
            val width = (right - left) / edge
            val centre = when {
                keepInside && expectedWidth > width * 1.25 -> {
                    // A wide head can lead into a narrow slide. Keep the old
                    // anchor only while it is still inside the visible strip.
                    val inset = (right - left) * 0.18
                    lane.coerceIn(laneOf(left + inset, y.toDouble()), laneOf(right - inset, y.toDouble()))
                }
                expectedWidth > width * 1.25 || expectedWidth > 0 && width > expectedWidth * 1.45 -> {
                    val leftCentre = laneOf(left.toDouble(), y.toDouble()) + expectedWidth / 2
                    val rightCentre = laneOf(right.toDouble(), y.toDouble()) - expectedWidth / 2
                    lane.coerceIn(min(leftCentre, rightCentre), max(leftCentre, rightCentre))
                }
                else -> laneOf((left + right - 1) / 2.0, y.toDouble())
            }
            val cost = abs(lane - centre) + abs(expectedWidth - width) * 0.68
            val previous = best
            if (previous == null || cost < previous.cost) best = RibbonMatch(centre, cost, width)
        }

        var left = 320 - edge.toInt()
        val offset = y * WIDTH
        while (left < 320 + edge) {
            if (!ribbonColor(offset + left, expectedWidth > 0, follow)) {
                left++
                continue
            }
            var right = left + 1
            var probe = right
            val maxGap = if (expectedWidth > 0) 7 else 3
            while (probe < 320 + edge && probe - right <= maxGap) {
                if (ribbonColor(offset + probe, expectedWidth > 0, follow)) right = probe + 1
                probe++
            }
            consider(left, right)
            if (expectedWidth > 0 && right >= start && left <= end && right - left > expectedWidth * edge * 1.45) {
                // Two ribbons can touch without a black gap. In lightweight Live,
                // a stable change in purple fill still marks their boundary.
                overlappingRibbonBoundary(offset, left, right, max(12, edge.toInt() / 10))?.let { boundary ->
                    consider(left, boundary)
                    consider(boundary, right)
                }
            }
            left = right
        }
        return best
    }

    private fun overlappingRibbonBoundary(offset: Int, left: Int, right: Int, margin: Int): Int? {
        val background = backdrop?.takeIf { useBackdrop } ?: return null
        var best = 32
        var boundary: Int? = null
        for (x in left + margin..right - margin step 3) {
            val a = offset + x - 6
            val b = offset + x + 6
            if ((background[a] and 0xFCFCFC) != 0 || (background[b] and 0xFCFCFC) != 0 ||
                !ribbonColor(a, true) || !ribbonColor(b, true)
            ) continue
            val first = pixels[a] and 255
            val second = pixels[b] and 255
            val noise = abs(first - (pixels[a - 4] and 255)) + abs(second - (pixels[b + 4] and 255))
            val difference = abs(first - second) - noise
            if (difference > best) {
                best = difference
                boundary = x
            }
        }
        return boundary
    }

    private fun matchesLaneEdges(band: Band, y: Double): Boolean {
        val edge = halfWidth(y)
        // Default notes span one or more of the 12 lane subdivisions. Their coloured fill
        // is inset a few pixels from the outline, so check width and midpoint with tolerance.
        val cells = (band.right - band.left + 4) * 6 / edge
        val midpoint = (laneOf((band.left + band.right) / 2.0, y) + 1) * 12
        return cells in 0.65..12.4 && abs(cells - Math.rint(cells)) <= 0.42 &&
            abs(midpoint - Math.rint(midpoint)) <= 0.40
    }

    private fun luminance(x: Int, y: Int): Int {
        val pixel = pixels[y * WIDTH + x]
        return ((pixel shr 16 and 255) + (pixel shr 8 and 255) + (pixel and 255)) / 3
    }

    private fun ribbonColor(index: Int, held: Boolean, follow: Boolean = false): Boolean {
        val pixel = pixels[index]
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        if (b >= 148 && b - r >= 28 && r - g in 7..78 && g >= 55 ||
            held && b >= 161 && b - r >= 18 && b - g >= 24 && r - g in -9..70 && g >= 70
        ) return true

        val background = if (useBackdrop) backdrop?.get(index) else null
        if (background == null) return false
        // An interrupted slide fades. Follow the remaining path on a dark static
        // background only when a finger is already tracking that ribbon.
        if (follow && (background and 0xFCFCFC) == 0 &&
            b in 37..105 && b - r in 12..47 && r - g in 7..37
        ) return true
        val backgroundR = background shr 16 and 255
        val backgroundG = background shr 8 and 255
        val backgroundB = background and 255
        val deltaB = b - backgroundB
        return backgroundR - backgroundB >= 22 && backgroundR - backgroundG >= 35 &&
            deltaB >= 17 && deltaB - (r - backgroundR) >= 18 &&
            deltaB - (g - backgroundG) >= 11 && g - backgroundG in -9..47 &&
            r - backgroundR in -24..35
    }

    fun resetBackdrop() {
        backdrop = null
        backdropSamples = 0
        backdropMismatch = 0
        useBackdrop = false
    }

    private fun updateBackdrop() {
        val reference = backdrop
        if (reference == null) {
            backdrop = pixels.copyOf()
            return
        }
        // These points lie outside the notes, judgement feedback and Life HUD. Enable the
        // translucent-ribbon comparison only on frames with a matching static backdrop.
        var similar = 0
        for (y in 48..225 step 29) {
            for (x in BACKDROP_COLUMNS) {
                val i = y * WIDTH + x
                val shift = pixels[i]
                val old = reference[i]
                if (abs((shift shr 16 and 255) - (old shr 16 and 255)) <= 18 &&
                    abs((shift shr 8 and 255) - (old shr 8 and 255)) <= 18 &&
                    abs((shift and 255) - (old and 255)) <= 18
                ) similar++
            }
        }
        if (similar >= 19) {
            backdropSamples++
            backdropMismatch = 0
        } else if (++backdropMismatch >= 8 || backdropSamples < 5) {
            pixels.copyInto(reference)
            backdropSamples = 0
            backdropMismatch = 0
        }
        useBackdrop = backdropSamples >= 5 && similar >= 19
    }

    private fun noteColor(pixel: Int): LiveNoteKind? {
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        return when {
            g >= 237 && g - r >= 112 && b >= 156 -> LiveNoteKind.SKILL
            b >= 233 && g >= 216 && b - g in -4..34 && g - r >= 31 -> LiveNoteKind.TAP
            r >= 225 && g >= 113 && b in 60..169 && r - b >= 66 && g >= b - 9 -> LiveNoteKind.ACCENT
            r >= 222 && b >= 229 && g in 183..230 && r - g in 5..38 && b - r in 12..46 -> LiveNoteKind.HOLD
            g >= 226 && g - r >= 34 && g - b >= 20 && b >= 105 -> LiveNoteKind.RIGHT
            r >= 233 && g >= 162 && r - g >= 29 && r - b in 15..65 && b - g in 9..38 -> LiveNoteKind.LEFT
            r >= 224 && b >= 222 && g in 95..185 && min(r, b) - g >= 38 -> LiveNoteKind.SKILL
            else -> null
        }
    }

    companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        const val JUDGE_Y = 290.5
        private val BACKDROP_COLUMNS = intArrayOf(35, 68, 576, 613)
        private fun halfWidth(y: Double) = 27 + 0.755 * y
        fun laneOf(x: Double, y: Double) = (x - 320) / halfWidth(y)
        fun judgeX(lane: Double): Double = 320 + lane.coerceIn(-1.0, 1.0) * halfWidth(JUDGE_Y)

        // Distance on the chart is proportional to reciprocal projected width.
        fun depth(y: Double) = 1.0 / halfWidth(y)

        fun yAtDepth(depth: Double): Double = (1.0 / depth - 27) / 0.755
    }
}
