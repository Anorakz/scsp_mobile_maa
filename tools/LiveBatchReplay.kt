package com.aliothmoon.maafw.livetool

import java.io.File
import javax.imageio.ImageIO

/** Pass a played NORMAL song with a next row, an unplayed song, a played final row and a paid team. */
fun main(args: Array<String>) {
    require(args.size == 4)
    val pixels = IntArray(640 * 360)
    fun load(index: Int) {
        val image = ImageIO.read(File(args[index]))
        for (i in pixels.indices) pixels[i] = image.getRGB(
            (2 * (i % 640) + 1) * image.width / 1280, (2 * (i / 640) + 1) * image.height / 720,
        )
    }
    val taps = mutableListOf<Pair<Int, Int>>()
    val input = object : LiveEffectSetup.Input {
        override fun tap(x: Int, y: Int) = taps.add(x to y)
        override fun swipe(yFrom: Int, yTo: Int) = error("unexpected swipe")
    }
    fun begin(index: Int): LiveBatchNavigation {
        load(index)
        taps.clear()
        val nav = LiveBatchNavigation(pixels)
        nav.prepare(1000, input, true)
        check(taps.single() == (124 to 291))
        nav.prepare(2500, input, true)
        check(taps.last() == (261 to 267))
        return nav
    }
    val stuck = begin(0)
    for (time in 3700L..8500L step 1200L)
        check(stuck.prepare(time, input, true) == LiveBatchNavigation.Step.FINDING)
    check(stuck.prepare(9700, input, true) == LiveBatchNavigation.Step.BLOCKED)
    val lagged = begin(0)
    lagged.prepare(3700, input, true)
    lagged.prepare(4900, input, true)
    load(1)
    lagged.prepare(6100, input, true)
    check(taps.last() == (578 to 335))
    load(3)
    val count = taps.size
    lagged.prepare(7600, input, true)
    check(lagged.prepare(10300, input, true) == LiveBatchNavigation.Step.REQUIRES_ZERO_LB)
    check(taps.size == count)
    val end = begin(2)
    end.prepare(3700, input, true)
    end.prepare(4900, input, true)
    check(end.prepare(6100, input, true) == LiveBatchNavigation.Step.COMPLETE)
    println("Batch replay passed")
}
