package com.aliothmoon.maafw.livetool

import java.awt.Image
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Replay a Japanese team screen, Live settings and the detail tab with its first effect ON. */
fun main(args: Array<String>) {
    require(args.size == 4) { "expected left inset in 640px coordinates, team.png, settings.png, detail.png" }
    val inset = args[0].toInt()
    val pixels = IntArray(640 * 360)
    fun load(index: Int) {
        val image = ImageIO.read(File(args[index]))
        val frame = BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB)
        val graphics = frame.createGraphics()
        try {
            graphics.drawImage(image.getScaledInstance(640, 360, Image.SCALE_AREA_AVERAGING), 0, 0, null)
        } finally {
            graphics.dispose()
        }
        frame.getRGB(0, 0, 640, 360, pixels, 0, 640)
    }
    val taps = mutableListOf<Pair<Int, Int>>()
    val input = object : LiveEffectSetup.Input {
        override fun tap(x: Int, y: Int) = taps.add(x to y)
        override fun swipe(yFrom: Int, yTo: Int) = error("unexpected swipe")
    }
    load(1)
    val skip = LiveEffectSetup(pixels, false)
    check(skip.update(1000, input) == LiveEffectSetup.Result.READY && taps.isEmpty())
    val setup = LiveEffectSetup(pixels, true)
    check(setup.update(1000, input) == LiveEffectSetup.Result.PREPARING)
    check(taps.single() == (74 + inset to 336))
    load(2)
    check(LiveEffectSetup(pixels, false).update(3000, input) == LiveEffectSetup.Result.WAITING)
    // Simulate loss of the tiny white title strokes on a mirrored display.
    for (y in 24..40) for (x in 287..353) pixels[y * 640 + x + inset / 2] = pixels[y * 640 + 160]
    setup.update(3000, input)
    check(taps[1] == (320 + inset / 2 to 58))
    load(3)
    setup.update(5000, input)
    check(taps.size == 3 && taps.last().first == 584 + inset / 2 && taps.last().second in 225..231)
    println("Team and settings replay passed: $taps")
}
