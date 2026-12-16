package com.aliothmoon.maafw.livetool

import java.io.File
import javax.imageio.ImageIO

/** Pass 16:9 screenshots of home, event hub, song list with cup banner, EXPERT, normal team, MASTER, playing, paused, EXPERT ready, MASTER ready and MASTER playing. */
fun main(args: Array<String>) {
    require(args.size == 11)
    val frames = args.map { path ->
        val image = ImageIO.read(File(path))
        IntArray(640 * 360) { i -> image.getRGB((2 * (i % 640) + 1) * image.width / 1280, (2 * (i / 640) + 1) * image.height / 720) }
    }
    val (home, hub, list, cup, team) = frames
    val master = frames[5]
    val (hud, pause, retry, masterReady, masterHud) = frames.drop(6)
    for (frame in frames) {
        val vision = LiveVision(frame)
        for (mode in listOf(LiveEntry.EXPERT, LiveEntry.MASTER)) {
            val event = LiveEventEntry(mode, frame)
            check(event.hasHud(vision) == (frame === hud || frame === masterHud)) { "HUD sample ${frames.indexOf(frame)}" }
            val ready = if (mode == LiveEntry.EXPERT) retry else masterReady
            check(event.atReadyScreen() == (frame === ready)) { "Wrong ready screen for $mode" }
        }
    }
    check(!LiveVision(hud).hasLiveHud())
    check(!LiveVision(masterHud).hasLiveHud())
    val taps = mutableListOf<Pair<Int, Int>>()
    val input = object : LiveEffectSetup.Input {
        override fun tap(x: Int, y: Int): Boolean = taps.add(x to y)
        override fun swipe(yFrom: Int, yTo: Int) = error("unexpected swipe")
    }
    fun verify(mode: LiveEntry, frame: IntArray, target: Pair<Int, Int>?) {
        taps.clear()
        val nav = LiveEventEntry(mode, frame)
        nav.update(1000, input)
        check(taps.isEmpty())
        nav.update(1200, input)
        nav.update(3000, input)
        nav.update(3200, input)
        check(taps == listOfNotNull(target)) { "$mode expected $target got $taps" }
    }
    for (mode in listOf(LiveEntry.EXPERT, LiveEntry.MASTER)) {
        verify(mode, home, 570 to 80)
        verify(mode, list, 340 to 336)
        for (frame in listOf(hub, team, pause, retry, masterReady, hud, masterHud, IntArray(640 * 360))) verify(mode, frame, null)
        verify(mode, cup, if (mode == LiveEntry.MASTER) 487 to 330 else null)
        verify(mode, master, if (mode == LiveEntry.EXPERT) 435 to 330 else null)
        val nav = LiveEventEntry(mode, if (mode == LiveEntry.EXPERT) cup else master)
        nav.update(1000, input)
        check(nav.arrived)
    }
    for (frame in frames) verify(LiveEntry.NORMAL, frame, null)
    for (isCup in listOf(false, true)) {
        taps.clear()
        LiveEffectSetup(cup, true, isCup).update(1000, input)
        check(taps == if (isCup) listOf(174 to 336) else emptyList())
    }
    for ((frame, cupMode) in listOf(team to false, cup to true, master to true)) {
        taps.clear()
        val setup = LiveEffectSetup(frame, false, cupMode)
        check(setup.update(1000, input) == LiveEffectSetup.Result.READY)
        check(taps.isEmpty())
        check("unchanged" in setup.summary())
    }
    check(LiveEffectSetup(list, false).update(1000, input) == LiveEffectSetup.Result.WAITING)
    println("Event navigation replay passed")
}
