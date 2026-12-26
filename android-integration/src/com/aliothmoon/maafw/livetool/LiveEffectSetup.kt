package com.aliothmoon.maafw.livetool

import kotlin.math.abs

/** Operates only on the Japanese Live settings and stops on unverified controls. */
internal class LiveEffectSetup(private val pixels: IntArray, private val checkEffects: Boolean, private val cup: Boolean = false) {
    enum class Result { WAITING, PREPARING, READY, FAILED, FRAME_RATE_FAILED }

    interface Input {
        fun tap(x: Int, y: Int): Boolean
        fun swipe(yFrom: Int, yTo: Int)
    }

    private enum class ControlState { ENABLED, DISABLED, LOCKED, UNKNOWN }

    private val verified = BooleanArray(LiveEffectLabels.effects.size)
    private var started = 0L
    private var nextAction = 0L
    private var atTop = false
    private var openAttempts = 0
    private var done = false
    private var ready = false
    private var locked = 0
    private var scrolls = 0
    private var scanningBack = false
    private var pending = -1
    private var retries = 0
    private var frameRateVerified = false
    private var frameRateScrolls = 0
    private var frameRateAttempts = 0
    private var frameRateConfirmAttempts = 0

    fun summary(): String {
        if (!checkEffects) return "fps=unchanged effects=skipped"
        val effects = "off=${verified.count { it } - locked} locked=$locked " +
            "pending=${verified.indices.filterNot { verified[it] }}"
        val frameRate = if (frameRateVerified) "120" else "unverified"
        return "fps=$frameRate $effects"
    }

    var leftInset = 0
        private set
    private val center get() = leftInset / 2

    private fun atEntry(): Boolean {
        if (cup) return LiveEventEntry.isCup(pixels)
        if (!blueAt(580, 343, 0)) return false
        leftInset = teamInset(pixels) ?: if (anchored(LiveEffectLabels.team, 0)) 0 else return false
        return true
    }

    fun update(now: Long, input: Input): Result {
        if (ready) return Result.READY
        if (!checkEffects) {
            // Wait for the actual entry page even when the settings menu is disabled.
            ready = atEntry()
            return if (ready) Result.READY else Result.WAITING
        }
        if (started != 0L && now - started > 65_000) {
            return if (!frameRateVerified && verified.all { it }) Result.FRAME_RATE_FAILED else Result.FAILED
        }
        if (now < nextAction) return if (started == 0L) Result.WAITING else Result.PREPARING

        if (frameRateAttempts > 0 && anchored(LiveEffectLabels.frameRateDialog) &&
            anchored(LiveEffectLabels.frameRateIncrease) && blueAt(384, 277)
        ) {
            if (frameRateConfirmAttempts++ >= 3) return Result.FRAME_RATE_FAILED
            input.tap(center + 384, 281)
            nextAction = now + 850
            return Result.PREPARING
        }

        val inSettings = neutralAt(310, 295) && (anchored(LiveEffectLabels.settings) || hasSettingsLayout())
        if (!inSettings) {
            if (!atEntry()) {
                return if (started == 0L) Result.WAITING else Result.PREPARING
            }
            if (done) {
                ready = true
                return Result.READY
            }
            if (openAttempts >= 3) return Result.FAILED
            if (started == 0L) started = now
            openAttempts++
            input.tap(if (cup) 174 else 74 + leftInset, 336)
            nextAction = now + 1_250
            return Result.PREPARING
        }

        if (started == 0L) started = now
        if (!blueAt(270, 55)) {
            input.tap(center + 320, 58)
            nextAction = now + 650
            return Result.PREPARING
        }

        if (verified.all { it }) return configureFrameRate(now, input)

        if (!atTop) {
            val first = LiveEffectLabels.effects.first().second
            atTop = (first.y - 5..first.y + 5).any { matches(first, it) >= 0.73 }
            if (!atTop && scrolls < 6) {
                input.swipe(104, 274)
                scrolls++
                nextAction = now + 1_020
                return Result.PREPARING
            }
            if (!atTop) return Result.FAILED
            scrolls = 0
        }

        for ((index, option) in LiveEffectLabels.effects.withIndex()) {
            if (verified[index]) continue
            val (type, caption) = option
            val y = controlRow(type, caption)
                ?: if (type == EffectControl.RADIO) controlRow(type, LiveEffectLabels.supportOff) else null
            if (y == null) continue
            val control = controlState(type, y)
            when (control) {
                ControlState.DISABLED, ControlState.LOCKED -> {
                    verified[index] = true
                    if (control == ControlState.LOCKED) locked++
                    if (pending == index) pending = -1
                }
                ControlState.ENABLED -> {
                    retries = if (pending == index) retries + 1 else 0
                    if (retries >= 3) return Result.FAILED
                    pending = index
                    input.tap(center + (if (type == EffectControl.RADIO) 326 else 584), y)
                    nextAction = now + 470
                    return Result.PREPARING
                }
                ControlState.UNKNOWN -> Unit
            }
        }

        if (verified.all { it }) return configureFrameRate(now, input)
        if (scrolls++ >= 42) return Result.FAILED
        // A short reverse pass exposes labels that crossed a clipped edge on the way down.
        if (!scanningBack && anchored(LiveEffectLabels.bottom)) scanningBack = true
        if (scanningBack) input.swipe(168, 220) else input.swipe(242, 165)
        nextAction = now + 1_020
        return Result.PREPARING
    }

    // Thin white title strokes may disappear during display mirroring. Only use this
    // fallback after opening the menu ourselves, with the preview and tabs visible.
    private fun hasSettingsLayout(): Boolean {
        if (openAttempts == 0 || !blueAt(145, 31) || !blueAt(460, 31)) return false
        if (luminanceAt(40, 155) > 90 || luminanceAt(255, 155) > 90) return false
        if (listOf(150, 270, 397).count { blueAt(it, 58) } != 1) return false
        return LiveBatchLabels.CLOSE.matches(pixels, center) ||
            (neutralAt(279, 312) && neutralAt(361, 312) &&
                (300..340).count { x -> (309..317).any { luminanceAt(x, it) < 145 } } >= 14)
    }

    private fun configureFrameRate(now: Long, input: Input): Result {
        val option = LiveEffectLabels.highFrameRate
        val row = (75..228).firstNotNullOfOrNull { heading ->
            if (matches(LiveEffectLabels.bottom, heading) < 0.80) null
            else (heading + 42..heading + 46).firstOrNull { matches(option, it) >= 0.82 }
                ?.plus(option.controlOffset)
        }
        if (row == null) {
            if (frameRateScrolls++ >= 11) return Result.FRAME_RATE_FAILED
            input.swipe(261, 92)
            nextAction = now + 1_020
            return Result.PREPARING
        }

        val high = (row - 2..row + 2).count { blueAt(507, it) } >= 3
        val normal = (row - 2..row + 2).count { blueAt(406, it) } >= 3
        if (high && !normal) {
            frameRateVerified = true
            if (!done && input.tap(center + 320, 313)) done = true
            nextAction = now + 650
        } else {
            if (frameRateAttempts++ >= 3) return Result.FRAME_RATE_FAILED
            if (normal && !high) input.tap(center + 507, row)
            nextAction = now + 700
        }
        return Result.PREPARING
    }

    private fun controlRow(type: EffectControl, caption: Caption): Int? {
        var best = 0.73
        var result: Int? = null
        for (y in 75..273) {
            val target = y + caption.controlOffset
            if (target !in 79..280) continue
            val score = matches(caption, y)
            if (score < best) continue
            val visible = (target - 1..target + 1).minByOrNull { row ->
                if (controlState(type, row) == ControlState.UNKNOWN) 10 else abs(row - target)
            } ?: continue
            if (controlState(type, visible) != ControlState.UNKNOWN) {
                best = score
                result = visible
            }
        }
        return result
    }

    private fun anchored(caption: Caption, offset: Int = center): Boolean =
        (caption.y - 2..caption.y + 2).any { matches(caption, it, offset) >= 0.72 }

    // Odd insets put the dialog on a half pixel. Check both neighboring raster positions.
    private fun matches(caption: Caption, y: Int, offset: Int = center): Double {
        val score = scoreAt(caption, y, offset)
        return if (offset == center && leftInset % 2 != 0) maxOf(score, scoreAt(caption, y, offset + 1)) else score
    }

    private fun scoreAt(caption: Caption, y: Int, offset: Int): Double {
        val foreground = sample(caption.text, caption.x + offset, y, caption.ink)
        val background = sample(caption.surroundings, caption.x + offset, y, caption.ink)
        return 0.78 * foreground + 0.22 * (1.0 - background)
    }

    private fun sample(points: ByteArray, x: Int, y: Int, ink: Ink): Double {
        var hits = 0
        for (i in points.indices step 2) {
            val pixel = pixels[(y + (points[i + 1].toInt() and 255)) * LiveVision.WIDTH + x + (points[i].toInt() and 255)]
            val r = (pixel shr 16) and 255
            val g = (pixel shr 8) and 255
            val b = pixel and 255
            val match = when (ink) {
                Ink.BLUE -> b > 150 && g - r > 50 && b - r > 50
                Ink.DARK -> r + g + b < 470
                Ink.WHITE -> r > 185 && g > 210 && b > 219 && b - r < 74
            }
            if (match) hits++
        }
        return hits * 2.0 / points.size
    }

    private fun controlState(type: EffectControl, y: Int): ControlState {
        if (type == EffectControl.RADIO) {
            val ring = (y - 2..y + 2).any {
                luminanceAt(331, it) >= 234 && luminanceAt(331, it) - luminanceAt(332, it) >= 12
            }
            if (!ring) return ControlState.UNKNOWN
            return when {
                (y - 2..y + 2).count { blueAt(326, it) } >= 2 -> ControlState.DISABLED
                neutralAt(326, y) && neutralAt(324, y + 2) -> ControlState.ENABLED
                else -> ControlState.UNKNOWN
            }
        }
        if (type == EffectControl.LOCKABLE && luminanceAt(550, y) in 115..195) return ControlState.LOCKED
        if (neutralAt(600, y) && luminanceAt(600, y) > 220 &&
            (y - 2..y + 2).count { blueAt(564, it) } >= 3
        ) return ControlState.ENABLED
        return if (neutralAt(568, y) && neutralAt(600, y) &&
            (y - 2..y + 2).count { luminanceAt(600, it) in 185..225 } >= 3
        ) ControlState.DISABLED else ControlState.UNKNOWN
    }

    private fun blueAt(x: Int, y: Int, offset: Int = center): Boolean {
        val p = pixels[y * LiveVision.WIDTH + x + offset]
        val red = p shr 16 and 255
        return minOf(p and 255, p shr 8 and 255) - red > 50 && (p and 255) > 145
    }

    private fun neutralAt(x: Int, y: Int): Boolean {
        val p = pixels[y * LiveVision.WIDTH + x + center]
        val r = p shr 16 and 255
        val g = p shr 8 and 255
        return minOf(r, g, p and 255) > 167 && abs((p and 255) - r) < 27
    }

    private fun luminanceAt(x: Int, y: Int): Int {
        val p = pixels[y * LiveVision.WIDTH + x + center]
        return ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255)) / 3
    }
}
