package com.aliothmoon.maafw.livetool

import java.lang.Long.bitCount
import java.util.Base64
import kotlin.math.sqrt

internal class LiveMenuSample(
    private val left: Int,
    private val top: Int,
    private val columns: Int,
    private val spacing: Int,
    private val threshold: Double,
    encoded: String,
) {
    private val values = Base64.getDecoder().decode(encoded).map { (it.toInt() and 255).toDouble() }
    private val mean = values.average()
    private val centered = values.map { it - mean }.toDoubleArray()
    private val energy = centered.sumOf { it * it }

    fun matches(pixels: IntArray, offset: Int = 0): Boolean =
        findOffset(pixels, offset - 2..offset + 2) != null

    fun findOffset(pixels: IntArray, offsets: IntRange): Int? {
        for (dy in intArrayOf(0, -1, 1, -2, 2)) for (dx in offsets) {
            if (left + dx < 0 || left + dx + (columns - 1) * spacing >= LiveVision.WIDTH) continue
            var sum = 0.0
            var squares = 0.0
            var product = 0.0
            for (index in centered.indices) {
                val y = top + index / columns * spacing + dy
                val x = left + index % columns * spacing + dx
                val lum = luminance(pixels[y * LiveVision.WIDTH + x])
                sum += lum
                squares += lum * lum
                product += lum * centered[index]
            }
            val variance = squares - sum * sum / centered.size
            if (variance > 0.0 && product >= threshold * sqrt(energy * variance)) return dx
        }
        return null
    }
}

// The left toolbar follows the display cutout. START and the cost stay right-aligned.
internal fun teamInset(pixels: IntArray): Int? {
    if (!LiveBatchLabels.START.matches(pixels)) return null
    return LiveBatchLabels.TEAM.findOffset(pixels, 0..64)
}

private fun luminance(pixel: Int): Double =
    (pixel shr 16 and 255) * 0.299 + (pixel shr 8 and 255) * 0.587 + (pixel and 255) * 0.114

/** Walks the visible song list and starts only positively matched 0 LB rounds. */
internal class LiveBatchNavigation(private val pixels: IntArray) {
    enum class Step { FINDING, TEAM, STARTED, NEXT_ROUND, COMPLETE, BLOCKED, REQUIRES_ZERO_LB }
    private enum class Page { ENTER, SCAN, ADVANCE, TEAM, LIVE, SETTLE }

    private class SongKey(private val jacket: Long, private val title: Long) {
        fun matches(other: SongKey): Boolean = bitCount(jacket xor other.jacket) <= 5 &&
            bitCount(title xor other.title) <= 4
    }

    private var page = Page.ENTER
    private var actionAfter = 0L
    private var expiresAt = 0L
    private var displayChanges = 0
    private var advanceRetries = 0
    private var emptyProbes = 0
    private var scanned = 0
    private var stalled = 0
    private var costPendingSince = 0L
    private var zeroCostFrames = 0
    private var position: SongKey? = null
    private var sawSettlement = false
    private val attempted = mutableListOf<SongKey>()
    var completed = 0
        private set
    val awaitingHud: Boolean get() = page == Page.LIVE
    fun summary() = "batchPage=$page batchSettled=$completed scanned=$scanned stalled=$stalled"

    fun prepare(now: Long, input: LiveEffectSetup.Input, allowStart: Boolean): Step {
        if (expiresAt == 0L) expiresAt = now + MENU_TIMEOUT
        if (now > expiresAt) return Step.BLOCKED
        if (now < actionAfter) return Step.FINDING
        val labels = LiveBatchLabels
        return when (page) {
            Page.ENTER -> {
                when {
                    eventResultReady() -> {
                        if (!input.tap(579, 336)) return Step.BLOCKED
                        actionAfter = now + 1_800
                    }
                    shows(labels.SONGS) && shows(labels.TOP) -> {
                        if (!input.tap(124, 291)) return Step.BLOCKED
                        change(Page.SCAN, now, 1_200)
                    }
                    else -> {
                        val inset = teamInset(pixels) ?: return Step.FINDING
                        if (!input.tap(24 + inset, 335)) return Step.BLOCKED
                        actionAfter = now + 1_800
                    }
                }
                Step.FINDING
            }
            Page.SCAN, Page.ADVANCE -> {
                if (!shows(labels.SONGS)) return Step.FINDING
                if (!shows(labels.TECHNICAL)) {
                    if (++displayChanges > 5 || !shows(labels.STATS_BUTTON) || !input.tap(123, 332)) {
                        return Step.BLOCKED
                    }
                    actionAfter = now + 700
                    return Step.FINDING
                }
                displayChanges = 0
                val song = songKey()
                if (page == Page.ADVANCE && position?.matches(song) == true) {
                    // A delayed or dropped click is not proof of the end of the list.
                    if (hasNextRow()) {
                        emptyProbes = 0
                        stalled++
                    } else if (++emptyProbes >= 3) return Step.COMPLETE
                    if (++advanceRetries > 5) return Step.BLOCKED
                    val tapped = if (advanceRetries % 2 == 1) input.tap(212, 265) else input.tap(303, 258)
                    if (!tapped) return Step.BLOCKED
                    actionAfter = now + 1_100
                    return Step.FINDING
                }
                advanceRetries = 0
                emptyProbes = 0
                val needsPlay = attempted.none { it.matches(song) } && unplayed()
                if (needsPlay && (!shows(labels.DECIDE) || !blueControl(577, 341))) return Step.FINDING
                position = song
                scanned++
                if (needsPlay) {
                    if (!input.tap(578, 335)) return Step.BLOCKED
                    change(Page.TEAM, now, 1_100, 75_000)
                } else {
                    if (!input.tap(261, 267)) return Step.BLOCKED
                    change(Page.ADVANCE, now, 850)
                }
                Step.FINDING
            }
            Page.TEAM -> {
                if (shows(labels.VOCAL_OFFER) && shows(labels.LATER)) {
                    if (!input.tap(255, 325)) return Step.BLOCKED
                    actionAfter = now + 1_100
                } else if (blueControl(577, 341) && teamInset(pixels) != null) {
                    if (!hasZeroCost()) {
                        zeroCostFrames = 0
                        if (costPendingSince == 0L) costPendingSince = now
                        return if (now - costPendingSince >= 2_500) Step.REQUIRES_ZERO_LB else Step.FINDING
                    }
                    costPendingSince = 0
                    if (++zeroCostFrames < 2) return Step.FINDING
                    if (allowStart) {
                        if (!input.tap(580, 335)) return Step.BLOCKED
                        attempted.add(checkNotNull(position))
                        change(Page.LIVE, now, 500, 65_000)
                        return Step.STARTED
                    }
                    return Step.TEAM
                }
                Step.FINDING
            }
            Page.LIVE -> Step.STARTED
            Page.SETTLE -> Step.FINDING
        }
    }

    fun beginSettlement(now: Long) {
        if (page == Page.LIVE) {
            sawSettlement = false
            change(Page.SETTLE, now, 0, 65_000)
        }
    }

    fun settle(now: Long, input: LiveEffectSetup.Input, outcome: LiveResultVision.Outcome?): Step {
        if (now > expiresAt) return Step.BLOCKED
        if (now < actionAfter) return Step.FINDING
        val labels = LiveBatchLabels
        if (shows(labels.SONGS) && shows(labels.TOP) && shows(labels.STATS_BUTTON)) {
            if (!sawSettlement) return Step.BLOCKED
            completed++
            change(Page.SCAN, now, 1_000)
            return Step.NEXT_ROUND
        }
        if (outcome != null) sawSettlement = true
        val button = when {
            outcome != null && (shows(labels.RESULT_SKIP) || shows(labels.RESULT_SKIP_SAMPLED)) -> 606 to 18
            outcome != null && shows(labels.RESULT_IDOL_BACK) && shows(labels.RESULT_IDOL_OK) -> 579 to 336
            eventResultReady() -> 579 to 336
            (shows(labels.GIFT_RECEIPT) || shows(labels.SONG_REWARDS) || shows(labels.REWARD_RECEIPT_SAMPLED) ||
                shows(labels.SONG_REWARD_LIST_SAMPLED)) &&
                (shows(labels.CLOSE) || shows(labels.REWARD_CLOSE_SAMPLED)) -> 319 to 314
            shows(labels.LEVEL_UP) && shows(labels.LEVEL_BONUS) -> 320 to 210
            (shows(labels.MASTER) || shows(labels.MASTER_RATE)) && shows(labels.OK_MODAL) -> 320 to 245
            else -> return Step.FINDING
        }
        if (!input.tap(button.first, button.second)) return Step.BLOCKED
        sawSettlement = true
        actionAfter = now + 1_350
        return Step.FINDING
    }

    private fun shows(label: LiveMenuSample): Boolean = label.matches(pixels)

    private fun eventResultReady(): Boolean {
        val labels = LiveBatchLabels
        if (shows(labels.EVENT_RESULT) && shows(labels.EVENT_OK)) return true
        // The translucent header changes with the idol animation. Check the fixed
        // score and bonus bars as well as the actual OK control on this layout.
        if (!shows(labels.EVENT_OK_SAMPLED) && !shows(labels.RESULT_IDOL_OK)) return false
        if (!shows(labels.EVENT_RESULT_SAMPLED) && !shows(labels.EVENT_BONUS)) return false
        return listOf(108, 134, 161, 188, 214).all { y ->
            (100..140 step 5).count { x ->
                val pixel = pixels[y * LiveVision.WIDTH + x]
                val red = pixel shr 16 and 255
                val green = pixel shr 8 and 255
                val blue = pixel and 255
                if (y < 180) blue > 220 && green > 175 && blue - red > 35
                else red > 220 && green in 120..220 && blue < 65
            } >= 7
        }
    }

    private fun change(next: Page, now: Long, delay: Long, timeout: Long = MENU_TIMEOUT) {
        page = next
        actionAfter = now + delay
        expiresAt = now + timeout
        if (next == Page.TEAM) {
            costPendingSince = 0
            zeroCostFrames = 0
        }
    }

    private fun blueControl(x: Int, y: Int): Boolean {
        val pixel = pixels[y * LiveVision.WIDTH + x]
        val red = pixel shr 16 and 255
        return (pixel and 255) - red >= 50 && (pixel shr 8 and 255) - red >= 28
    }

    private fun hasNextRow(): Boolean {
        if (shows(LiveBatchLabels.NEXT_TECHNICAL)) return true
        // The white body and dark lower edge of the slanted card remain visible
        // even when the small TECHNICAL label is blurred during scrolling.
        return (195..375 step 10).count { x ->
            val bottom = 313 - (x - 195) * 21 / 100
            val body = (bottom - 38..bottom - 8 step 3).count { y ->
                luminance(pixels[y * LiveVision.WIDTH + x]) > 212
            }
            body >= 7 && (bottom - 6..bottom + 5).any { y ->
                luminance(pixels[y * LiveVision.WIDTH + x]) < 152
            }
        } >= 12
    }

    private fun unplayed(): Boolean {
        if (!shows(LiveBatchLabels.ZERO_SCORE) || !shows(LiveBatchLabels.ZERO_RATE)) return false
        // On the angled card, all preceding score digits would lie in this band.
        return (282..316).sumOf { x ->
            val y = 208 + (324 - x) / 12
            (y - 3..y + 3).count { row -> luminance(pixels[row * LiveVision.WIDTH + x]) < 130 }
        } <= 5
    }

    private fun hasZeroCost(): Boolean {
        if (!shows(LiveBatchLabels.ZERO_COST)) return false
        // The cost label is white at x0 and orange whenever any LB is spent.
        val orange = (482..501).sumOf { x ->
            (338..348).count { y ->
                val pixel = pixels[y * LiveVision.WIDTH + x]
                val red = pixel shr 16 and 255
                val green = pixel shr 8 and 255
                val blue = pixel and 255
                red >= 145 && red - green >= 28 && green - blue >= 26
            }
        }
        return orange < 3
    }

    private fun songKey(): SongKey {
        var jacket = 0L
        var title = 0L
        for (row in 0..7) for (column in 0..7) {
            val y = 100 + row * 14
            val x = 465 + column * 13
            val index = y * LiveVision.WIDTH + x
            jacket = (jacket shl 1) or if (luminance(pixels[index]) > luminance(pixels[index + 8])) 1 else 0
            val textX = 207 + column * 23
            val textY = 172 - column + row
            title = (title shl 1) or if (luminance(pixels[textY * LiveVision.WIDTH + textX]) < 179) 1 else 0
        }
        return SongKey(jacket, title)
    }

    private companion object {
        const val MENU_TIMEOUT = 35_000L
    }
}
