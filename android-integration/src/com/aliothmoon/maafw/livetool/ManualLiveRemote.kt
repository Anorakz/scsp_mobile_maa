package com.aliothmoon.maafw.livetool

import android.os.SystemClock
import com.aliothmoon.maafw.bridge.InputControlUtils
import com.aliothmoon.maafw.bridge.NativeBridgeLib
import com.aliothmoon.maafw.remote.internal.ActivityUtils
import com.aliothmoon.maafw.remote.internal.DisplayLifecycle
import com.aliothmoon.maafw.remote.internal.PrimaryDisplayManager
import com.aliothmoon.maafw.third.Ln
import kotlin.math.roundToInt

internal const val SCSP_GAME = "com.bandainamcoent.shinycolorsprism"

internal object ManualLiveState {
    const val IDLE = 0
    const val WAITING = 1
    const val PLAYING = 2
    const val ENDED = 3
    const val STOPPED = 4
    const val TIMEOUT = 5
    const val FAILED = 6
    const val BUSY = 7
    const val PREPARING = 8
    const val READY = 9
    const val EFFECTS_FAILED = 10
    const val REVIEWING = 11
    const val VERIFIED_CLEAR = 12
    const val LOW_LIFE = 13
    const val NOT_CLEARED = 14
    const val REVIEW_UNAVAILABLE = 15
    const val BATCH_SCANNING = 16
    const val BATCH_COMPLETE = 17
    const val BATCH_BLOCKED = 18
    const val BATCH_ZERO_LB = 19
    const val FRAME_RATE_FAILED = 20
    const val CUP_WAITING = 22
    const val CUP_READY = 24
    const val CUP_RETRY = 25
    fun active(state: Int) = state == CUP_RETRY || state == CUP_WAITING || state == CUP_READY || state == WAITING || state == PREPARING || state == READY ||
        state == PLAYING || state == REVIEWING || state == BATCH_SCANNING
}

/** Keeps input and frame processing in the existing privileged display process. */
internal class ManualLiveRemote {
    @Volatile var status = ManualLiveState.IDLE
        private set
    @Volatile var finalLife = -1
        private set
    @Volatile var attempts = 0
        private set
    @Volatile private var stopRequested = false
    @Volatile private var worker: Thread? = null
    val active: Boolean get() = worker != null

    // Called with DisplayLifecycle.lock by RemoteServiceImpl.
    fun start(review: Boolean, effects: Boolean, unplayed: Boolean, entry: Int): Int {
        val mode = LiveEntry.entries.firstOrNull { it.id == entry } ?: return ManualLiveState.FAILED
        if (mode != LiveEntry.NORMAL && (review || unplayed)) return ManualLiveState.FAILED
        if (active) return ManualLiveState.BUSY
        com.aliothmoon.maafw.remote.internal.ScreenManager.refresh()
        // The remote service has verified that a queue is idle and no background display
        // is owned. Replace the foreground preview's capture with a smaller Live capture.
        PrimaryDisplayManager.stop()
        stopRequested = false
        finalLife = -1
        attempts = 0
        status = when (mode) {
            LiveEntry.NORMAL -> ManualLiveState.WAITING
            LiveEntry.EXPERT, LiveEntry.MASTER -> ManualLiveState.CUP_WAITING
        }
        val thread = Thread({ run(review, effects, unplayed, mode) }, "scsp-manual-live").apply { isDaemon = true }
        worker = thread
        thread.start()
        return status
    }

    fun stop() {
        stopRequested = true
    }

    private class Round {
        var hudFrames = 0
        var firstHud = 0L
        var lastHud = 0L
        var frames = 0
        var totalFrameAge = 0L
        var captureGaps = 0
        var skippedFrames = 0L
        var processingMs = 0L
        var life = -1
        var lifeAt = 0L
        var lowLifeAfter = -1L
        var lastOutcome: LiveResultVision.Outcome? = null
        var outcomeFrames = 0
        var reported = false
        var nextResultProbe = 0L

        fun stableOutcome(outcome: LiveResultVision.Outcome?): Boolean {
            outcomeFrames = if (outcome != null && outcome == lastOutcome) outcomeFrames + 1 else 1
            lastOutcome = outcome
            return outcome != null && outcomeFrames >= 2
        }

        fun endingLife() = if (lastHud - lifeAt <= 350) life else -1

        fun summary() = "frames=$frames duration=${lastHud - firstHud}ms frameAge=${totalFrameAge / maxOf(frames, 1)}ms " +
            "gapsOver85ms=$captureGaps skippedFrames=$skippedFrames processingMs=${processingMs / maxOf(frames, 1)} " +
            "lowLifeAfterMs=$lowLifeAfter"
    }

    private fun run(review: Boolean, prepareEffects: Boolean, unplayed: Boolean, mode: LiveEntry) {
        var captureStarted = false
        var terminal = ManualLiveState.STOPPED
        val pixels = IntArray(LiveVision.WIDTH * LiveVision.HEIGHT)
        val vision = LiveVision(pixels)
        val result = if (review || unplayed) LiveResultVision(pixels) else null
        val batch = if (unplayed) LiveBatchNavigation(pixels) else null
        val touch = PrimaryLiveTouch()
        val player = LivePlayer(vision, touch)
        val event = if (mode == LiveEntry.NORMAL) null else LiveEventEntry(mode, pixels)
        var effectSetup = LiveEffectSetup(pixels, prepareEffects, cup = event != null)
        var round = Round()
        try {
            if (stopRequested) return
            PrimaryDisplayManager.start(requestedWidth = LiveVision.WIDTH)
            captureStarted = true
            val deadline = SystemClock.uptimeMillis() + ROUND_TIMEOUT_MS
            var frameNumber = -1L
            var currentHud = false
            var nextCheck = 0L
            var gameOnTop = false
            var gameOnTopSince = 0L
            var lastGameAt = SystemClock.uptimeMillis()
            var lastCapture = SystemClock.uptimeMillis()
            var lastTimestamp = -1L
            var settingsReady = false
            var batchTeamConfirmed = false
            var nextMenuProbe = 0L
            while (!stopRequested) {
                val now = SystemClock.uptimeMillis()
                if (now >= nextCheck) {
                    nextCheck = now + 180
                    val top = ActivityUtils.probeDisplay(0) as? ActivityUtils.DisplayOccupancy.Occupied
                    val isGame = top?.topPackage == SCSP_GAME
                    if (isGame && !gameOnTop) gameOnTopSince = now
                    if (isGame) lastGameAt = now
                    gameOnTop = isGame
                    if (!gameOnTop) player.reset()
                }
                val count = NativeBridgeLib.getFrameCount()
                val skipped = if (frameNumber >= 0 && count > frameNumber) count - frameNumber - 1 else 0
                val timestamp = if (frameNumber != count) {
                    frameNumber = count
                    if (gameOnTop) NativeBridgeLib.copyManualLiveFrame(pixels) else -1L
                } else null
                // Repeated capture timestamps must not stall already scheduled touches.
                if (timestamp != null && (timestamp <= 0 || timestamp != lastTimestamp)) {
                    lastTimestamp = timestamp
                    currentHud = settingsReady && timestamp >= 0 && (batch == null || batch.awaitingHud) &&
                        (event?.hasHud(vision) ?: vision.hasLiveHud()) && touch.updateSize()
                    if (currentHud) {
                        val age = ((System.nanoTime() - timestamp) / 1_000_000)
                            .takeIf { it in 0..180 }?.coerceAtMost(120) ?: 0
                        val capturedAt = SystemClock.uptimeMillis() - age
                        round.totalFrameAge += age
                        if (round.firstHud == 0L) round.firstHud = now
                        else if (now - round.lastHud > 85) round.captureGaps++
                        round.frames++
                        round.skippedFrames += skipped
                        round.lastHud = now
                        if (review) result?.lifePermille()?.let {
                            round.life = it
                            round.lifeAt = now
                            if (it <= 500 && round.lowLifeAfter < 0) round.lowLifeAfter = now - round.firstHud
                        }
                        if (++round.hudFrames >= 3) {
                            if (status != ManualLiveState.PLAYING) Ln.i("SCSP manual Live: HUD confirmed")
                            status = ManualLiveState.PLAYING
                            val startedAt = SystemClock.uptimeMillis()
                            player.frame(capturedAt, age)
                            round.processingMs += SystemClock.uptimeMillis() - startedAt
                        }
                    } else if (!gameOnTop || round.lastHud == 0L || now - round.lastHud >= HUD_GRACE_MS) {
                        round.hudFrames = 0
                        player.reset()
                    }

                    val menuVisible = timestamp >= 0 && now - gameOnTopSince >= 700 && touch.updateSize()
                    if (!currentHud && menuVisible && round.lastHud == 0L && batch != null && now >= nextMenuProbe) {
                        nextMenuProbe = now + 150
                        when (batch.prepare(now, touch, settingsReady)) {
                            LiveBatchNavigation.Step.TEAM -> batchTeamConfirmed = true
                            LiveBatchNavigation.Step.COMPLETE -> {
                                terminal = ManualLiveState.BATCH_COMPLETE
                                break
                            }
                            LiveBatchNavigation.Step.BLOCKED -> {
                                terminal = ManualLiveState.BATCH_BLOCKED
                                break
                            }
                            LiveBatchNavigation.Step.REQUIRES_ZERO_LB -> {
                                terminal = ManualLiveState.BATCH_ZERO_LB
                                break
                            }
                            LiveBatchNavigation.Step.FINDING -> {
                                if (!batchTeamConfirmed) status = ManualLiveState.BATCH_SCANNING
                            }
                            else -> Unit
                        }
                    }
                    if (menuVisible && !settingsReady && (batch == null || batchTeamConfirmed)) {
                        if (event != null && !event.arrived && event.atReadyScreen()) {
                            player.master = mode == LiveEntry.MASTER
                            settingsReady = true
                            status = ManualLiveState.CUP_RETRY
                            Ln.i("SCSP manual Live: attached at challenge ready screen entry=$mode")
                        } else event?.update(now, touch)
                        if (event == null || event.arrived) when (effectSetup.update(now, touch)) {
                            LiveEffectSetup.Result.WAITING -> Unit
                            LiveEffectSetup.Result.PREPARING -> status = ManualLiveState.PREPARING
                            LiveEffectSetup.Result.READY -> {
                                player.master = mode == LiveEntry.MASTER ||
                                    (event == null && LiveBatchLabels.TEAM_MASTER.matches(pixels, effectSetup.leftInset))
                                val masterLevel31 = event == null && player.master &&
                                    LiveBatchLabels.TEAM_LEVEL_31.matches(pixels, effectSetup.leftInset)
                                vision.followWideHeadTransitions = masterLevel31
                                player.masterLevel31 = masterLevel31
                                settingsReady = true
                                status = when (mode) {
                                    LiveEntry.NORMAL -> ManualLiveState.READY
                                    LiveEntry.EXPERT, LiveEntry.MASTER -> ManualLiveState.CUP_READY
                                }
                                val setup = if (prepareEffects) "settings verified" else "settings skipped"
                                Ln.i("SCSP manual Live: $setup ${effectSetup.summary()} " +
                                    "wideHeadTransitions=${vision.followWideHeadTransitions} entry=$mode")
                            }
                            LiveEffectSetup.Result.FAILED -> {
                                terminal = ManualLiveState.EFFECTS_FAILED
                                break
                            }
                            LiveEffectSetup.Result.FRAME_RATE_FAILED -> {
                                terminal = ManualLiveState.FRAME_RATE_FAILED
                                break
                            }
                        }
                    }
                    if (result != null && menuVisible && round.lastHud > 0 && now - round.lastHud >= 650 &&
                        now >= round.nextResultProbe
                    ) {
                        round.nextResultProbe = now + 120
                        status = ManualLiveState.REVIEWING
                        val outcome = result.outcome()
                        if (round.stableOutcome(outcome)) {
                            finalLife = round.endingLife()
                            if (batch == null) {
                                terminal = verdict(outcome, finalLife)
                                break
                            }
                            if (review && !round.reported) {
                                Ln.i("SCSP manual Live: batch round=${attempts + 1} state=${verdict(outcome, finalLife)} " +
                                    "lifePermille=$finalLife ${round.summary()}")
                                round.reported = true
                            }
                        }
                        if (batch != null && (outcome != null || now - round.lastHud >= 2_500)) {
                            batch.beginSettlement(now)
                            val verifiedOutcome = outcome.takeIf { !review || round.reported }
                            when (batch.settle(now, touch, verifiedOutcome)) {
                                LiveBatchNavigation.Step.NEXT_ROUND -> {
                                    attempts = batch.completed
                                    Ln.i("SCSP manual Live: batch completed=$attempts")
                                    round = Round()
                                    vision.resetBackdrop()
                                    effectSetup = LiveEffectSetup(pixels, prepareEffects)
                                    settingsReady = false
                                    batchTeamConfirmed = false
                                    status = ManualLiveState.BATCH_SCANNING
                                }
                                LiveBatchNavigation.Step.BLOCKED -> {
                                    terminal = ManualLiveState.BATCH_BLOCKED
                                    break
                                }
                                else -> Unit
                            }
                        }
                    }
                    lastCapture = now
                }
                if (currentHud && round.hudFrames >= 3 && gameOnTop && now - round.lastHud < LivePlayer.MAX_PREDICTION_MS) {
                    player.advance(SystemClock.uptimeMillis())
                } else if (now - lastCapture >= LivePlayer.MAX_PREDICTION_MS) {
                    player.reset()
                }
                val postLiveWait = if (review || unplayed) 70_000 else 5_000
                if ((round.lastHud > 0 && now - round.lastHud > postLiveWait) ||
                    (round.firstHud > 0 && now - round.firstHud > ROUND_TIMEOUT_MS) ||
                    (batch == null && round.firstHud == 0L && now >= deadline) || (batch != null && now - lastGameAt > 45_000)
                ) {
                    terminal = when {
                        batch != null -> ManualLiveState.BATCH_BLOCKED
                        round.lastHud == 0L -> ManualLiveState.TIMEOUT
                        review -> ManualLiveState.REVIEW_UNAVAILABLE
                        else -> ManualLiveState.ENDED
                    }
                    break
                }
                SystemClock.sleep(3)
            }
            Ln.i("SCSP manual Live: state=$terminal ${round.summary()} review=$review lifePermille=$finalLife " +
                "batch=$unplayed attempts=$attempts effects=$prepareEffects ${effectSetup.summary()} " +
                "${batch?.summary().orEmpty()} ${player.summary()}")
        } catch (error: Throwable) {
            Ln.e("SCSP manual Live failed", error)
            terminal = ManualLiveState.FAILED
        } finally {
            runCatching { player.reset() }
            runCatching { InputControlUtils.cancel(0) }
            synchronized(DisplayLifecycle.lock) {
                if (captureStarted) runCatching { PrimaryDisplayManager.stop() }
                    .onFailure { Ln.e("SCSP manual Live capture cleanup failed", it) }
                status = terminal
                worker = null
            }
        }
    }

    private fun verdict(outcome: LiveResultVision.Outcome?, life: Int): Int = when {
        outcome == LiveResultVision.Outcome.FAILED -> ManualLiveState.NOT_CLEARED
        outcome == null || life < 0 -> ManualLiveState.REVIEW_UNAVAILABLE
        life > 500 -> ManualLiveState.VERIFIED_CLEAR
        else -> ManualLiveState.LOW_LIFE
    }

    private companion object {
        const val HUD_GRACE_MS = 100L
        const val ROUND_TIMEOUT_MS = 480_000L
    }

    private class PrimaryLiveTouch : LiveTouch, LiveEffectSetup.Input {
        private var width = 0
        private var height = 0

        fun updateSize(): Boolean {
            val size = PrimaryDisplayManager.getTouchSize() ?: return false
            width = size.first
            height = size.second
            return width > height && width > 0
        }

        private fun screenX(x: Int) = (x.toDouble() * width / LiveVision.WIDTH).roundToInt()
        private fun screenY(y: Double = LiveVision.JUDGE_Y) = (y * height / LiveVision.HEIGHT).roundToInt()

        override fun tap(x: Int, y: Int): Boolean {
            val sx = screenX(x)
            val sy = screenY(y.toDouble())
            if (InputControlUtils.downForLive(sx, sy, 0) != InputControlUtils.TouchResult.DELIVERED) return false
            SystemClock.sleep(50)
            return InputControlUtils.up(sx, sy, 0, 0)
        }

        override fun swipe(yFrom: Int, yTo: Int) {
            val x = screenX(505)
            if (InputControlUtils.downForLive(x, screenY(yFrom.toDouble()), 0) != InputControlUtils.TouchResult.DELIVERED) return
            for (step in 1..12) {
                SystemClock.sleep(34)
                val y = yFrom + (yTo - yFrom) * step / 12.0
                InputControlUtils.move(x, screenY(y), 0, 0)
            }
            InputControlUtils.up(x, screenY(yTo.toDouble()), 0, 0)
        }

        override fun down(contact: Int, x: Int): Boolean = InputControlUtils.downForLive(screenX(x), screenY(), contact) ==
            InputControlUtils.TouchResult.DELIVERED

        override fun move(contact: Int, x: Int) {
            InputControlUtils.move(screenX(x), screenY(), contact, 0)
        }

        override fun up(contact: Int, x: Int) {
            InputControlUtils.up(screenX(x), screenY(), contact, 0)
        }
    }
}

