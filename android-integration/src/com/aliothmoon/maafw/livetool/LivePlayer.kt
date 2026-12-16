package com.aliothmoon.maafw.livetool

import kotlin.math.abs
import kotlin.math.roundToInt

internal interface LiveTouch {
    fun down(contact: Int, x: Int): Boolean
    fun move(contact: Int, x: Int)
    fun up(contact: Int, x: Int)
}

internal class LivePlayer(private val vision: LiveVision, private val touch: LiveTouch) {
    var masterLevel31 = false
    var master = false
        set(value) {
            field = value
            vision.normalizeMasterPairs = value
        }

    private data class Track(
        var note: LiveNote,
        var observed: Long,
        val firstObserved: Long = observed,
        val firstY: Double = note.y,
        var positionAt: Long = observed,
        var positionY: Double = note.y,
        var speed: Double = 0.0,
        var samples: Int = 1,
        var hasRibbon: Boolean = note.hasRibbon,
        var fired: Boolean = false,
        var paired: Boolean = false,
        var mixedChord: Boolean = false,
    ) {
        fun due(fallbackSpeed: Double): Long {
            val velocity = when {
                speed == 0.0 -> fallbackSpeed
                fallbackSpeed == 0.0 -> speed
                else -> {
                    val local = speed.coerceIn(fallbackSpeed * 0.76, fallbackSpeed * 1.31)
                    val localWeight = if (samples <= 3) 0.35 else 0.70
                    local * localWeight + fallbackSpeed * (1.0 - localWeight)
                }
            }
            if (velocity <= 0.0) return Long.MAX_VALUE
            return positionAt + ((LiveVision.depth(positionY) - LiveVision.depth(LiveVision.JUDGE_Y)) / velocity).toLong()
        }
    }

    private data class Finger(
        val id: Int,
        val startedAt: Long,
        var lane: Double,
        var x: Int,
        var releaseAt: Long,
        var hold: Boolean,
        var lastRibbon: Long,
        val width: Double,
        var tailAt: Long = Long.MAX_VALUE,
        var markerAt: Long = Long.MIN_VALUE,
        var flick: Int = 0,
        var flickAt: Long = Long.MAX_VALUE,
        var ribbonLane: Double = lane,
        var motion: RibbonMotion? = null,
        var sweep: Int = 0,
        var nextStep: Long = 0,
        var pendingFlick: Track? = null,
        var inward: Track? = null,
        var crossingAt: Long? = null,
        var run: RibbonMotion? = null,
        val holdHead: Double? = null,
    )

    private data class RibbonMotion(val from: Double, val to: Double, val start: Long, val duration: Long) {
        fun laneAt(now: Long) = from + (to - from) * ((now - start).toDouble() / duration).coerceIn(0.0, 1.0)
    }

    private data class PlayedNote(val kind: LiveNoteKind, val lane: Double, val due: Long, val downAt: Long, val staircase: Boolean)

    private val tracks = ArrayList<Track>()
    private val fingers = ArrayList<Finger>()
    private val recentNotes = ArrayList<PlayedNote>()
    private var lastFrame = 0L
    private var framePeriod = 17.0
    private val played = IntArray(LiveNoteKind.entries.size)
    private var chordGroups = 0
    private var lastStart = Long.MIN_VALUE / 2
    private var lastWasChord = false
    private var slideMoves = 0
    private var scrollSpeed = 0.0
    private var lastCalibratedSpeed = 0.0
    private var holdTails = 0
    private var rescued = 0
    private var runs = 0
    private var mixedStarts = 0
    private var heldFlicks = 0
    private var duplicateTails = 0
    private var headPresses = 0
    private var crossings = 0
    private var crossingUntil = Long.MIN_VALUE
    private var holdTimeouts = 0
    private var resumedHoldTails = 0
    private var midSlideFlicks = 0
    private var fallbackHolds = 0
    private var lateStarts = 0
    private var lateStartsWithFewSamples = 0
    private var lateStartsWithOneSample = 0

    fun summary(): String = LiveNoteKind.entries.joinToString(" ") { "${it.name}=${played[it.ordinal]}" } +
        " runs=$runs mixedStarts=$mixedStarts heldFlicks=$heldFlicks duplicateTails=$duplicateTails headPresses=$headPresses crossings=$crossings rescued=$rescued chords=$chordGroups slideMoves=$slideMoves holdTails=$holdTails holdTimeouts=$holdTimeouts" +
        " resumedHoldTails=$resumedHoldTails midSlideFlicks=$midSlideFlicks" +
        " fallbackHolds=$fallbackHolds lateStarts=$lateStarts lateStartsWithFewSamples=$lateStartsWithFewSamples" +
        " lateStartsWithOneSample=$lateStartsWithOneSample" +
        " scrollDepthPerSecond=${lastCalibratedSpeed * 1000.0}"

    fun frame(now: Long, captureAge: Long = 0) {
        val interval = now - lastFrame
        if (interval in 8..85) framePeriod = framePeriod * 0.90 + interval * 0.10
        lastFrame = now
        tracks.removeAll { now - it.observed > if (it.fired || it.samples < 3) 110 else 190 }
        val speeds = ArrayList<Double>()
        // At the highest chart speed, caps can move much farther in one
        // rendered frame than the fixed limit for slower charts permits.
        val speedLimit = MAX_SCROLL_SPEED + ((scrollSpeed - 0.000038) * 2.5).coerceIn(0.0, 0.000020)
        val maxTrackSpeed = if (scrollSpeed == 0.0) speedLimit
            else (scrollSpeed * 1.65).coerceIn(0.000031, speedLimit)
        val detected = vision.notes().sortedByDescending { it.y }
        for (note in detected) {
            // Two separated caps on one row are independent evidence even when
            // the next captured frame is already past the judgement line.
            val paired = scrollSpeed > 0 && note.y >= 145 &&
                (note.kind.flick != 0 || masterLevel31 && note.kind.isTap) &&
                note.width in 0.28..0.56 && !note.hasRibbon && !note.hasRibbonBelow &&
                detected.any { other ->
                    other.kind == note.kind && other.width in 0.28..0.56 &&
                        abs(note.y - other.y) <= 4 && abs(note.lane - other.lane) >= 0.60
                }
            // In a slow frame, a different cap in the same row also
            // confirms the note. Keep the original flick and hold timing.
            val mixedChord = masterLevel31 && scrollSpeed > 0.0000375 && note.y >= 164 &&
                note.width in 0.29..0.54 && note.kind != LiveNoteKind.SKILL &&
                detected.any { other ->
                    other.kind != note.kind && other.kind != LiveNoteKind.SKILL &&
                        other.width in 0.29..0.54 && abs(note.y - other.y) <= 3 &&
                        abs(note.lane - other.lane) >= 0.48
                }
            val noteDepth = LiveVision.depth(note.y)
            val match = tracks.asSequence().filter {
                // A duplicate capture refreshed observed, but the cap travelled
                // since positionAt. Use the same interval as the speed estimator.
                val elapsed = (now - it.positionAt).coerceAtMost(140L)
                sameGesture(it.note.kind, note.kind) && now - it.observed in 1..140 && abs(it.note.lane - note.lane) < 0.072 &&
                    abs(it.note.width - note.width) < maxOf(0.16, note.width * 0.23) &&
                    note.y >= it.note.y - 4 && (note.y <= it.positionY + 1.7 * elapsed + 14 ||
                        LiveVision.depth(it.positionY) - noteDepth <= maxTrackSpeed * elapsed)
            }.minByOrNull {
                val velocity = if (it.samples > 1) it.speed else scrollSpeed
                val expected = LiveVision.depth(it.positionY) - velocity * (now - it.positionAt)
                abs(noteDepth - expected) * 45_000 + abs(it.note.lane - note.lane) * 60
            }
            if (match == null) {
                if (note.y < 281 || (scrollSpeed > 0 && note.y <= 296)) {
                    tracks.add(Track(note, now, paired = paired, mixedChord = mixedChord))
                }
                continue
            }
            // A capture can repeat a rendered frame. Measure travel from the last
            // changed position so repeated pixels do not shorten the time interval.
            if (note.y > match.positionY + 2) {
                val speed = (LiveVision.depth(match.positionY) - noteDepth) / (now - match.positionAt)
                if (speed in 0.0000015..speedLimit) {
                    match.speed = if (match.samples == 1) speed else match.speed * 0.70 + speed * 0.30
                    match.samples++
                    if (match.samples >= 3) speeds.add(match.speed)
                }
                match.positionAt = now
                match.positionY = note.y
            }
            match.note = if (match.note.staircase) note.copy(staircase = true) else note
            match.paired = paired
            match.mixedChord = mixedChord
            match.hasRibbon = match.hasRibbon || note.hasRibbon
            match.observed = now
        }
        if (speeds.isNotEmpty()) {
            speeds.sort()
            val median = speeds[speeds.size / 2]
            scrollSpeed = if (scrollSpeed == 0.0) median else scrollSpeed * 0.92 + median * 0.08
            lastCalibratedSpeed = scrollSpeed
        }
        if (master && !masterLevel31 && now > crossingUntil && fingers.size >= 2) {
            tryCrossing(now)
        }
        val ribbonDepth = LiveVision.depth(LiveVision.JUDGE_Y) + scrollSpeed * (captureAge + slideLead())
        val ribbonRow = LiveVision.yAtDepth(ribbonDepth).roundToInt().coerceIn(238, 289)
        val horizon = framePeriod.roundToInt().coerceIn(10, 38).toLong()
        val nextRow = LiveVision.yAtDepth(ribbonDepth + scrollSpeed * horizon).roundToInt().coerceIn(160, ribbonRow)
        if (scrollSpeed > 0 && master) {
            for ((lane, width) in vision.fadedRibbons()) {
                if (fingers.any { abs(it.lane - lane) < width * 0.46 + 0.06 }) continue
                val id = (0 until 10).firstOrNull { id -> fingers.none { it.id == id } } ?: break
                val x = LiveVision.judgeX(lane).roundToInt()
                if (touch.down(id, x)) {
                    fingers.add(Finger(id, now, lane, x, Long.MAX_VALUE, true, now, width))
                    rescued++
                }
            }
        }
        val candidates = if (masterLevel31 && fingers.size >= 2) fingers.filter {
            it.hold && it.sweep == 0 && it.flick == 0 && it.tailAt == Long.MAX_VALUE &&
                it.releaseAt == Long.MAX_VALUE && now >= it.markerAt
        } else emptyList()
        val pair = if (candidates.size >= 2) vision.adjacentRibbons(ribbonRow) else null
        val left = if (pair != null) candidates.minBy { it.ribbonLane } else null
        val right = if (pair != null) candidates.asReversed().maxBy { it.ribbonLane } else null
        for (finger in fingers) {
            // A wide arrow can hide its outgoing ribbon until the next
            // capture. Reuse the original touch if that same cap confirms it.
            if (finger.pendingFlick?.hasRibbon == true && now <= finger.releaseAt) {
                finger.pendingFlick = null
                finger.releaseAt = Long.MAX_VALUE
                finger.hold = true
                finger.tailAt = Long.MAX_VALUE
                finger.lastRibbon = now
                midSlideFlicks++
            }
            if (!finger.hold || finger.sweep != 0) continue
            val elapsed = (now - finger.lastRibbon).coerceIn(0L, 60L)
            val anchorDepth = ribbonDepth - scrollSpeed * elapsed
            val anchorRow = LiveVision.yAtDepth(anchorDepth).roundToInt().coerceIn(ribbonRow, 298)
            val assigned = when {
                finger === left -> pair?.first
                finger === right -> pair?.second
                else -> null
            }
            val lane = assigned ?: vision.followRibbon(finger.ribbonLane, ribbonRow, anchorRow, finger.width) ?: continue
            // When two narrow paths overlap, reject a one-frame jump across
            // several lanes. Wide heads can legitimately narrow off center.
            val maxShift = if (masterLevel31 && finger.width < 1.60 && finger.lastRibbon != finger.startedAt) {
                (0.075 + elapsed * 0.009).coerceAtMost(0.43)
            } else 0.43
            if (assigned == null && abs(lane - finger.ribbonLane) > maxShift) continue
            if (masterLevel31 && finger.tailAt != Long.MAX_VALUE && now - finger.tailAt in 52..85 &&
                fingers.none { it !== finger && it.hold && abs(it.ribbonLane - lane) < 0.20 } &&
                vision.hasHeldRibbon(lane, ribbonRow)
            ) {
                finger.tailAt = Long.MAX_VALUE
                resumedHoldTails++
            }
            finger.lastRibbon = now
            finger.ribbonLane = lane
            finger.motion = null
            if (finger.flick == 0 && now >= finger.markerAt && finger.releaseAt == Long.MAX_VALUE) {
                moveHold(finger, lane)
                // The visible ribbon also describes the path until the next rendered frame.
                // Use a short interpolation so a continuous touch can stay on sharp bends.
                if (assigned == null && ribbonRow - nextRow >= 5) {
                    val next = vision.followRibbon(lane, nextRow, ribbonRow, finger.width)
                    if (next != null && abs(next - lane) in 0.015..0.27) {
                        finger.motion = RibbonMotion(lane, next, now + captureAge, horizon)
                    }
                }
            }
        }
    }

    // A mirrored pair can leave two long notes and continue across
    // the road. Require an inner step above the two outer heads before
    // committing either contact. A plain inward chord still releases.
    private fun tryCrossing(now: Long) {
        val left = fingers.firstOrNull { it.inward?.note?.kind == LiveNoteKind.RIGHT } ?: return
        val right = fingers.firstOrNull { it.inward?.note?.kind == LiveNoteKind.LEFT } ?: return
        val start = left.inward!!.due(scrollSpeed)
        if (abs(right.inward!!.due(scrollSpeed) - start) > 16 || now - start !in -60..50) return
        val step = tracks.firstOrNull {
            val n = it.note
            n.kind.flick != 0 && n.lane * n.kind.flick in -0.70..-0.36 &&
                n.width in 0.10..0.55 && now - it.observed < 45 &&
                it.due(scrollSpeed) - start in 12..64
        } ?: return
        if (step.note.width < 0.22 && step.note.y < 122) return
        crossings++
        crossingUntil = start + 235
        for (finger in listOf(left, right)) {
            finger.sweep = finger.inward!!.note.kind.flick
            finger.inward = null
            finger.crossingAt = start - 24
            finger.releaseAt = crossingUntil
            finger.hold = false
            finger.tailAt = Long.MAX_VALUE
        }
    }

    fun advance(now: Long) {
        val captureGap = now - lastFrame
        if (captureGap > MAX_PREDICTION_MS) {
            reset()
            return
        }
        recentNotes.removeAll { now - it.downAt > 215 }
        // Preserve timing headroom when a high speed moves through the same
        // screen rows in fewer milliseconds. Start from the same cap samples.
        val depthAdjustment = (scrollSpeed - 0.0000375).coerceAtLeast(0.0) * 210
        val matureY = LiveVision.yAtDepth(LiveVision.depth(145.0) + depthAdjustment).coerceAtLeast(121.0)
        val calibratedY = LiveVision.yAtDepth(LiveVision.depth(163.0) + depthAdjustment).coerceAtLeast(121.0)
        val ready = tracks.asSequence().filter {
            val mature = it.samples >= 3
            val prediction = captureGap > 85
            val followsChartSpeed = it.samples >= 2 && scrollSpeed > 0 &&
                abs(it.speed - scrollSpeed) <= scrollSpeed * 0.32
            // Fast chart speeds can cover the lower third in a few frames. Two
            // consistent observations plus the chart speed let us schedule earlier.
            val earliestY = when {
                it.note.staircase -> 110.0
                mature || it.paired || it.mixedChord -> matureY
                followsChartSpeed -> calibratedY
                master && scrollSpeed > 0.0000375 && it.note.kind == LiveNoteKind.TAP -> 190.0
                else -> 205.0
            }
            // Wait until more of a full-width swipe is visible before injecting it.
            val swipeY = if (masterLevel31 && it.note.kind.flick != 0 && it.note.width >= 1.60) 198.0 else 0.0
            !it.fired && (!prediction || mature) &&
                it.note.y >= maxOf(earliestY, swipeY) &&
                now - it.observed < (if (mature) MAX_PREDICTION_MS else 75)
        }.filter {
            val fullWidthAccent = it.note.kind == LiveNoteKind.ACCENT && it.note.width >= 1.75 && it.note.y >= 232
            // At 12x a first sighting at y=190 leaves about 36 ms. Waiting
            // for y=259 can lose the entire tap between successive frames.
            val lateMasterTap = master && scrollSpeed > 0.0000375 && it.note.kind == LiveNoteKind.TAP &&
                it.firstY >= 190 && it.note.width in 0.28..0.56 && !it.hasRibbon && !it.note.hasRibbonBelow
            val nearTap = lateMasterTap || (it.note.kind.isTap && it.firstY >= 246 && it.note.y >= 259)
            val nearFlick = it.note.kind.flick != 0 && (it.firstY >= 248 && it.note.y >= 259 ||
                master && !masterLevel31 && it.note.width in 0.42..0.55 && it.firstY >= 205 &&
                it.note.lane * it.note.kind.flick in -0.81..-0.70 && scrollSpeed > 0.0000375)
            val lateHold = it.note.kind == LiveNoteKind.HOLD && it.note.hasRibbon && !it.note.hasRibbonBelow &&
                it.firstY >= 252 && it.note.y >= 262
            it.samples >= 2 || (scrollSpeed > 0 && it.note.staircase) || (scrollSpeed > 0 && now - it.firstObserved < 45 &&
                (fullWidthAccent || nearTap || nearFlick || lateHold || it.paired || it.mixedChord))
        }.filter {
            val advance = when {
                it.note.kind.flick == 0 -> lead(it.note.kind)
                it.paired || it.note.staircase -> PAIRED_FLICK_LEAD + 20
                else -> lead(it.note.kind) + 29
            }
            now >= it.due(scrollSpeed) - advance
        }
            .sortedBy { it.due(scrollSpeed) }.toList()
        for (track in ready) {
            val due = track.due(scrollSpeed)
            // A delivery failure can occur during a chord. Keep the track until the hit window closes.
            track.fired = due < now - 62 || play(track, now, due)
            if (track.fired && track.samples == 1 && track.mixedChord && due >= now - 62) mixedStarts++
        }
        // Both inward strokes and their next step can arrive together.
        // Do not wait for another rendered frame to start their shared sweep.
        if (master && !masterLevel31 && ready.isNotEmpty() && now > crossingUntil && fingers.size >= 2) {
            tryCrossing(now)
        }
        for (finger in fingers) {
            val run = finger.run
            if (run != null) {
                val target = run.laneAt(now)
                if (abs(target - finger.lane) > 0.07) moveHold(finger, target)
                continue
            }
            val crossing = finger.crossingAt
            if (crossing != null && finger.flick == 0) {
                // Ten lane centres across the road. Interpolate through
                // the gap in the middle even if an arrow is occluded.
                val progress = ((now - crossing) * scrollSpeed / 0.00105).coerceIn(0.0, 9.0)
                val lane = finger.sweep * (-0.75 + progress / 6 + 0.075)
                if (progress >= 0.5 && abs(lane - finger.lane) >= 0.060) moveHold(finger, lane)
                continue
            }
            val motion = finger.motion
            if (motion != null && finger.flick == 0 && now >= finger.markerAt && finger.releaseAt == Long.MAX_VALUE) {
                val lane = motion.laneAt(now)
                if (abs(lane - finger.lane) >= maxOf(0.018, finger.width * 0.12)) moveHold(finger, lane)
            }
            if (finger.flick != 0 && now >= finger.flickAt) {
                val x = (finger.x + finger.flick * 35).coerceIn(31, 609)
                touch.move(finger.id, x)
                finger.x = x
                finger.flick = 0
                // A ribbon update in the same game frame can undo the swipe before it is read.
                finger.markerAt = maxOf(finger.markerAt, now + contactDuration())
            }
        }
        val iterator = fingers.iterator()
        while (iterator.hasNext()) {
            val finger = iterator.next()
            val ribbonGrace = if (finger.lastRibbon == finger.startedAt) 210 else 420
            val lostRibbon = finger.hold && now - finger.lastRibbon > ribbonGrace
            val passedTail = finger.tailAt != Long.MAX_VALUE && now >= finger.tailAt + 86
            if (now >= finger.releaseAt || lostRibbon || passedTail) {
                if (lostRibbon) holdTimeouts++
                touch.up(finger.id, finger.x)
                iterator.remove()
            }
        }
    }

    private fun play(track: Track, now: Long, due: Long): Boolean {
        val note = track.note
        // A partially obscured arrow can be picked up again as a thin cap
        // or as a single broad band spanning several steps of the same stroke.
        if (masterLevel31 && note.kind.flick != 0) {
            val direction = note.kind.flick
            if (fingers.any { it.run != null && it.sweep == direction && due <= it.releaseAt }) return true
            if (note.width in 0.27..0.37 && !note.hasRibbon && !note.hasRibbonBelow) {
                val outer = -note.lane * direction
                val held = when (outer) {
                    in 0.80..0.91 -> 0.75 * direction
                    in 0.29..0.39 -> -0.75 * direction
                    else -> null
                }
                // Narrow flicks beside a stationary hold alternate between
                // the outside edge and the lane next to the other hand.
                if (held != null && (fingers.any { it.hold && abs(it.lane - held) < 0.08 } ||
                    tracks.any { it.note.kind == LiveNoteKind.HOLD && it.hasRibbon &&
                        abs(it.note.lane - held) < 0.08 && abs(it.due(scrollSpeed) - due) < 25 })) {
                    val id = (0 until 10).firstOrNull { id -> fingers.none { it.id == id } } ?: return false
                    val start = (note.lane - direction * 0.055).coerceIn(-0.94, 0.94)
                    val end = if (outer > 0.7) direction * 0.38 else direction * 0.92
                    val x = LiveVision.judgeX(start).roundToInt()
                    if (!touch.down(id, x)) return false
                    val at = maxOf(now + 6, due - 40)
                    fingers.add(Finger(id, now, start, x, at + 125, false, now, note.width,
                        sweep = direction, run = RibbonMotion(start, end, at, 84)))
                    runs++
                    recentNotes.add(PlayedNote(note.kind, note.lane, due, now, false))
                    played[note.kind.ordinal]++
                    return true
                }
            }
        }
        val masterSweep = master && !masterLevel31
        if (note.kind.flick != 0 && due <= crossingUntil) return true
        if (masterSweep && !note.staircase && note.kind.flick != 0 &&
            note.width !in 0.28..0.56 && recentNotes.any {
                it.staircase && it.kind == note.kind && now - it.downAt < 95 &&
                    abs(note.lane - it.lane) < 0.55
            }) return true
        val rapidTap = note.kind.isTap && (masterLevel31 || master && note.width in 0.25..0.36 && scrollSpeed > 0.0000375)
        val duplicateWindow = if (rapidTap) 27L else 40L
        if (recentNotes.any { sameGesture(it.kind, note.kind) && abs(it.lane - note.lane) < 0.055 &&
                (abs(it.due - due) < duplicateWindow || !rapidTap && track.samples < 3 && now - it.downAt < 57) }) return true
        val existing = fingers.filter {
            it.hold && now - it.startedAt >= 55 && abs(it.lane - note.lane) < 0.23
        }
            .minByOrNull { abs(it.lane - note.lane) }
        val inwardHead = masterSweep && note.kind.flick != 0 && note.lane * note.kind.flick in -0.81..-0.70 &&
            note.width in 0.42..0.55 && scrollSpeed > 0.0000375
        val watch = master && note.kind.flick != 0 && note.width in 0.57..1.12
        val x = LiveVision.judgeX(note.lane).roundToInt()
        when {
            note.staircase -> {
                val direction = note.kind.flick
                val stepLead = if (masterSweep) 18 else 32
                val prior = fingers.firstOrNull {
                    it.sweep == direction && abs(note.lane - it.lane - direction / 6.0) < 0.045
                }
                // Keep both strokes moving even when multiple rows arrived together.
                if (prior != null && (now < prior.nextStep || prior.flick != 0 || now < due - stepLead)) return false
                val finger = prior ?: existing?.takeIf { note.hasRibbonBelow && it.sweep == 0 } ?: run {
                    val id = (0 until 12).firstOrNull { id -> fingers.none { it.id == id } } ?: return false
                    val start = x - direction * 16
                    if (!touch.down(id, start)) return false
                    Finger(id, now, note.lane, start, Long.MAX_VALUE, false, now, note.width).also { fingers.add(it) }
                }
                val end = abs(note.lane * direction + 1.0 / 12) < 0.04 || abs(note.lane * direction - 0.75) < 0.04
                finger.motion = null
                finger.tailAt = Long.MAX_VALUE
                finger.lane = note.lane
                finger.ribbonLane = note.lane
                finger.sweep = if (end) 0 else direction
                finger.hold = end && track.hasRibbon
                finger.lastRibbon = now
                val at = if (prior == null) maxOf(now + 12, due - stepLead) else now
                if (prior == null) {
                    finger.flick = direction
                    finger.flickAt = at
                } else {
                    finger.x = x + direction * 19
                    touch.move(finger.id, finger.x)
                }
                finger.nextStep = at + if (masterSweep) 22 else 17
                finger.markerAt = at + contactDuration()
                finger.releaseAt = if (finger.hold) Long.MAX_VALUE else if (end) finger.markerAt else at + 78
            }
            note.kind == LiveNoteKind.HOLD && existing != null &&
                (note.hasRibbonBelow || !track.hasRibbon) -> {
                // Consecutive short holds can leave a stale contact on top
                // of the new one. A clear gap above the cap confirms the end.
                if (masterLevel31 && note.clearTail && fingers.size >= 2) {
                    val stacked = fingers.filter {
                        it.hold && it.flick == 0 && it.sweep == 0 && it.holdHead != null &&
                            abs(it.holdHead - note.lane) < 0.06 && abs(it.lane - note.lane) < 0.08 &&
                            it.width in 0.40..0.55 && it.releaseAt == Long.MAX_VALUE
                    }
                    if (stacked.size >= 2 && stacked.any { now - it.startedAt in 110..220 }) {
                        for (finger in stacked) {
                            finger.motion = null
                            finger.markerAt = due + 70
                            finger.releaseAt = due + 55
                        }
                        duplicateTails++
                        holdTails++
                        recentNotes.add(PlayedNote(note.kind, note.lane, due, now, false))
                        return true
                    }
                }
                // In overlapping slides a new narrow head can be drawn
                // inside another ribbon. Keep the original path and give
                // the new head its own down event, once per cap.
                if (masterLevel31 && note.width in 0.40..0.55 && note.hasRibbonBelow &&
                    track.hasRibbon && fingers.count { it.hold } >= 2) {
                    val id = (0 until 10).firstOrNull { id -> fingers.none { it.id == id } } ?: return false
                    if (!touch.down(id, x)) return false
                    fingers.add(Finger(id, now, note.lane, x, maxOf(now + contactDuration(), due + 66),
                        false, now, note.width))
                    headPresses++
                    existing.markerAt = due + 12
                    existing.motion = null
                    moveHold(existing, note.lane)
                    existing.ribbonLane = note.lane
                    recentNotes.add(PlayedNote(note.kind, note.lane, due, now, false))
                    return true
                }
                if (now < due - slideLead()) return false
                moveHold(existing, note.lane)
                existing.ribbonLane = note.lane
                existing.motion = null
                existing.markerAt = due + 12
                if (!note.hasRibbon) {
                    existing.tailAt = due
                    holdTails++
                }
                return true
            }
            note.kind.flick != 0 && existing != null && note.hasRibbonBelow -> {
                existing.motion = null
                existing.pendingFlick = null
                existing.inward = track.takeIf { inwardHead }
                existing.flick = note.kind.flick
                existing.flickAt = maxOf(due - lead(note.kind), now + 12)
                if (note.hasRibbon || watch && track.hasRibbon) {
                    existing.tailAt = Long.MAX_VALUE
                    existing.releaseAt = Long.MAX_VALUE
                    midSlideFlicks++
                } else {
                    // In a hold-to-flick chord the held finger can finish
                    // its entire stroke before the cap reaches the line.
                    // Keep it down through judgement without delaying the other hand.
                    val narrowTail = masterLevel31 && note.width in 0.40..0.55
                    if (narrowTail) {
                        existing.flickAt = maxOf(existing.flickAt, due - 34)
                        existing.tailAt = Long.MAX_VALUE
                        heldFlicks++
                    }
                    existing.releaseAt = existing.flickAt + contactDuration()
                    if (narrowTail) {
                        existing.releaseAt = maxOf(existing.releaseAt, due + 28)
                    }

                    if (inwardHead) existing.releaseAt = maxOf(existing.releaseAt, due + 50)
                    if (watch) {
                        existing.pendingFlick = track
                        existing.releaseAt = maxOf(existing.releaseAt, due + 32)
                    }
                }
            }
            else -> {
                val contact = (0 until 12).firstOrNull { id -> fingers.none { it.id == id } } ?: return false
                val flickLead = if (track.paired || note.staircase) PAIRED_FLICK_LEAD else lead(note.kind)
                val flickAt = if (note.kind.flick != 0) maxOf(due - flickLead, now + 12) else Long.MAX_VALUE
                val hold = note.kind == LiveNoteKind.HOLD || track.hasRibbon && (!note.kind.isTap || !note.hasRibbonBelow)
                val releaseAt = when {
                    hold -> Long.MAX_VALUE
                    note.kind.flick != 0 -> flickAt + contactDuration()
                    else -> now + contactDuration()
                }
                val startX = (x - note.kind.flick * 10).coerceIn(31, 609)
                if (!touch.down(contact, startX)) return false
                if (now > due - lead(note.kind) + 16) {
                    lateStarts++
                    if (track.samples < 3) lateStartsWithFewSamples++
                    if (track.samples == 1) lateStartsWithOneSample++
                }
                if (hold && !track.hasRibbon) fallbackHolds++
                val finger = Finger(contact, now, note.lane, startX, releaseAt, hold, now, note.width,
                    flick = note.kind.flick, flickAt = flickAt,
                    holdHead = note.lane.takeIf { note.kind == LiveNoteKind.HOLD && !note.hasRibbonBelow })
                if (inwardHead) {
                    finger.inward = track
                    finger.releaseAt = maxOf(finger.releaseAt, due + 50)
                }
                if (watch && !hold) {
                    finger.pendingFlick = track
                    finger.releaseAt = maxOf(finger.releaseAt, due + 32)
                }
                fingers.add(finger)
                if (abs(now - lastStart) <= 10) {
                    if (!lastWasChord) chordGroups++
                    lastWasChord = true
                } else {
                    lastWasChord = false
                }
                lastStart = now
            }
        }
        recentNotes.add(PlayedNote(note.kind, note.lane, due, now, note.staircase))
        played[note.kind.ordinal]++
        return true
    }

    fun reset() {
        fingers.forEach { touch.up(it.id, it.x) }
        fingers.clear()
        tracks.clear()
        recentNotes.clear()
        crossingUntil = Long.MIN_VALUE
        scrollSpeed = 0.0
        framePeriod = 17.0
    }

    private fun moveHold(finger: Finger, lane: Double) {
        val x = LiveVision.judgeX(lane).roundToInt()
        if (abs(x - finger.x) >= 3) {
            touch.move(finger.id, x)
            finger.x = x
            slideMoves++
        }
        finger.lane = lane
    }

    private fun sameGesture(first: LiveNoteKind, second: LiveNoteKind) = first == second || first.isTap && second.isTap

    // Following the ribbon is continuous. Aim ahead by half a rendered frame rather
    // than using the lead for a new press, which would jump across a tight bend early.
    private fun slideLead() = (framePeriod / 2 + 9).roundToInt().coerceIn(18, 34)

    // Keep brief contacts down through the next game sample, including slow frames.
    private fun contactDuration() = (framePeriod + 8).roundToInt().coerceIn(30, 58)

    private fun lead(kind: LiveNoteKind): Long {
        val base = if (kind == LiveNoteKind.HOLD) HOLD_LEAD_MS else TAP_LEAD_MS
        val slowCaptureLead = ((framePeriod - 25) * 1.9).coerceIn(0.0, 42.0).roundToInt()
        // At high capture rates, Lv31 was hitting taps and flicks ahead of the judgement window.
        val fastCaptureCorrection = if (masterLevel31 && kind != LiveNoteKind.HOLD) {
            ((15.5 - framePeriod) * 2.6).coerceIn(0.0, 12.0).roundToInt()
        } else 0
        return base + slowCaptureLead - fastCaptureCorrection
    }

    companion object {
        const val MAX_PREDICTION_MS = 215L
        private const val MAX_SCROLL_SPEED = 0.000055
        private const val TAP_LEAD_MS = 60L
        private const val HOLD_LEAD_MS = 37L
        private const val PAIRED_FLICK_LEAD = 32L
    }
}
