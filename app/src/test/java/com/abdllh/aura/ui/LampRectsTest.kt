package com.abdllh.aura.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Where the lamps' light is drawn: the rects of a drawing, and the boxes that are shipped. */
class LampRectsTest {
    private fun LampRects.list() = (0 until count).map { at.copyOfRange(it * 4, it * 4 + 4).toList() }
    private fun LampRects.covers(x: Float, y: Float) = list().any { x >= it[0] && x <= it[2] && y >= it[1] && y <= it[3] }

    @Test fun apartTheyStayTwoAndOverEachOtherTheyBecomeOne() {
        val r = LampRects()
        r.add(500f, 300f, 540f, 330f)
        r.add(700f, 300f, 740f, 330f)
        assertEquals(2, r.count)
        r.add(505f, 302f, 545f, 332f)
        assertEquals(2, r.count)
        assertTrue(r.covers(501f, 301f) && r.covers(544f, 331f) && r.covers(739f, 329f))
        r.clear()
        assertEquals(0, r.count)
    }

    /** One that joins two others takes both in, and nothing is drawn twice over the most part. */
    @Test fun oneBetweenTwoJoinsThem() {
        val r = LampRects()
        r.add(500f, 300f, 540f, 340f)
        r.add(560f, 300f, 600f, 340f)
        r.add(530f, 300f, 570f, 340f)
        assertEquals(1, r.count)
        assertEquals(listOf(500f, 300f, 600f, 340f), r.list()[0])
    }

    @Test fun nothingOutsideTheStage() {
        val r = LampRects()
        r.add(0f, 0f, 380f, 180f)
        assertEquals(0, r.count)
        r.add(300f, 100f, 420f, 200f)
        assertEquals(listOf(CarGlView.RECT_X, CarGlView.RECT_Y, 420f, 200f), r.list()[0])
    }

    /** More than there is room for: the rest is left out, not written past the end. */
    @Test fun fullIsFull() {
        val r = LampRects(3)
        for (i in 0 until 5) r.add(400f + i * 50f, 200f, 410f + i * 50f, 210f)
        assertEquals(3, r.count)
    }

    /** A lamp's light in the floor lies as far under the line the car stands on as the lamp is above it. */
    @Test fun theFloorShowsItUpsideDown() {
        val hx = floatArrayOf(0f, 200f, 500f, 600f)
        val hy = floatArrayOf(250f, 250f, 250f, 250f)
        val r = LampRects()
        r.mirrored(100f, 180f, 60f, 30f, hx, hy, 0f, 0f, 1f, 400f, 200f)
        // (its bottom edge, 210, comes up at 290; its top edge, 180, at 320)
        assertTrue(r.covers(400f + 130f, 200f + 291f) && r.covers(400f + 130f, 200f + 315f))
        assertTrue(!r.covers(400f + 130f, 200f + 270f))
    }

    // --- what is shipped ---

    private val json = File("src/main/assets/car/car-lampmap.json").readText()
    private fun numbers(s: String) = Regex("-?\\d+").findAll(s).map { it.value.toInt() }.toList()
    private fun of(key: String) = numbers(Regex("\"$key\":\\[([^\\[\\]]*)\\]").find(json)!!.groupValues[1])
    private val frames = Regex("\\[([^\\[\\]]*)\\]").findAll(json.substringAfter("\"frames\":")).map { numbers(it.groupValues[1]) }.toList()

    private fun inside(boxes: List<List<Int>>, sheet: List<Int>, picture: List<Int>) {
        for (b in boxes) {
            assertTrue("$b", b[0] >= 0 && b[1] >= 0 && b[2] > 0 && b[3] > 0 && b[0] + b[2] <= picture[0] && b[1] + b[3] <= picture[1])
            // (a px of nothing round each: a filter reads over the edge)
            assertTrue("$b", b[4] >= 1 && b[5] >= 1 && b[4] + b[2] < sheet[0] && b[5] + b[3] < sheet[1])
        }
        for (i in boxes.indices) for (k in i + 1 until boxes.size) {
            val a = boxes[i]; val b = boxes[k]
            assertTrue("$a over $b", a[4] + a[2] + 1 < b[4] || b[4] + b[2] + 1 < a[4] || a[5] + a[3] + 1 < b[5] || b[5] + b[3] + 1 < a[5] || a[4] + a[2] + 1 == b[4] || b[4] + b[2] + 1 == a[4] || a[5] + a[3] + 1 == b[5] || b[5] + b[3] + 1 == a[5])
        }
    }

    @Test fun everyFrameHasItsLampsAndTheyLieInTheirSheet() {
        assertEquals(180, frames.size)
        assertTrue(frames.all { it.size % CarLampMap.STEP == 0 && it.size / CarLampMap.STEP in 1..CarLampMap.MOST })
        inside(frames.flatMap { it.chunked(CarLampMap.STEP) }, of("size"), listOf(668, 304))
        val rest = of("restBoxes").chunked(CarLampMap.STEP)
        assertTrue(rest.size in 1..CarLampMap.MOST)
        inside(rest, of("rest"), listOf(632, 330))
    }
}
