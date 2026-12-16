package com.aliothmoon.maafw.livetool

import java.io.DataInputStream
import java.io.File

/** Compare sampling rows on the same saved loss frames. Counts measure visibility, not game judgements. */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Expected a LiveDiagnosis .bin file followed by optional row numbers" }
    val rows = args.drop(1).map { it.toInt() }.ifEmpty { listOf(190, 238, 263) }
    require(rows.all { it in 124..267 }) { "Rows need 24 pixels of margin inside the saved crop" }
    val pixels = IntArray(LiveVision.WIDTH * LiveVision.HEIGHT)
    val vision = LiveVision(pixels)
    val seen = mutableSetOf<Long>()
    val counts = IntArray(rows.size)
    val crop = ByteArray(LiveVision.WIDTH * 192 * 3)
    DataInputStream(File(args.first()).inputStream().buffered()).use { input ->
        val markers = input.readInt()
        require(markers in 0..10000)
        repeat(markers) {
            input.readLong() // damage timestamp
            input.readInt() // life before
            input.readInt() // life after
            repeat(5) sample@{
                val timestamp = input.readLong()
                input.readFully(crop)
                if (timestamp <= 0 || !seen.add(timestamp)) return@sample
                var pos = 0
                fun channel() = crop[pos++].toInt() and 255
                for (i in 100 * LiveVision.WIDTH until 292 * LiveVision.WIDTH) {
                    pixels[i] = (channel() shl 16) or (channel() shl 8) or channel()
                }
                rows.forEachIndexed { index, row ->
                    val pair = vision.adjacentRibbons(row) ?: return@forEachIndexed
                    check(pair.first in -1.0..1.0 && pair.second in -1.0..1.0 && pair.first < pair.second)
                    counts[index]++
                }
            }
        }
        require(input.read() == -1) { "Unexpected trailing bytes" }
    }
    println("row,paired_frames,unique_frames")
    rows.forEachIndexed { index, row -> println("$row,${counts[index]},${seen.size}") }
}
