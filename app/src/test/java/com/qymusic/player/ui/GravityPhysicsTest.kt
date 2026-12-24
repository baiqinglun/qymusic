package com.qymusic.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GravityPhysicsTest {
    private fun body(time: Long, x: Float = 90f, vx: Float = 0f) =
        GravityBodySpec(time, 40f, 30f, x, vx)

    @Test fun fallingBodiesCollideAndStackAboveFloor() {
        val world = GravityPhysicsWorld(220f, 400f, 0L, listOf(body(0), body(1_200)))
        world.advanceTo(5_000)
        val bottom = world.bodies[0]
        val top = world.bodies[1]
        assertTrue(bottom.visible && top.visible)
        assertEquals(330f, bottom.y, 2f)
        assertTrue("上方方块应停在下方方块上", top.y + top.spec.height <= bottom.y + 2f)
        assertTrue("方块之间应接触", bottom.y - (top.y + top.spec.height) < 5f)
    }

    @Test fun overhangingBlockTipsAndFallsOffItsSupport() {
        val world = GravityPhysicsWorld(220f, 400f, 0L, listOf(body(0, 80f), body(1_300, 110f)))
        world.advanceTo(5_000)
        val top = world.bodies[1]
        assertTrue("重心超出支撑后应向外滑落", top.x > 120f)
        assertTrue("越过边缘后应落到地面", top.y > 320f)
        assertTrue("滑落时应发生翻转", kotlin.math.abs(top.angle) > 5f)
    }

    @Test fun centeredBlockRemainsSupported() {
        val world = GravityPhysicsWorld(220f, 400f, 0L, listOf(body(0, 80f), body(1_300, 80f)))
        world.advanceTo(5_000)
        val bottom = world.bodies[0]
        val top = world.bodies[1]
        assertTrue("重心在支撑范围内的方块应继续堆叠", top.y + top.spec.height <= bottom.y + 2f)
    }

    @Test fun sideWallsAndFloorContainTheBlocks() {
        val world = GravityPhysicsWorld(220f, 400f, 0L,
            listOf(body(0, 175f, 900f), body(200, 0f, -900f)))
        world.advanceTo(4_000)
        for (body in world.bodies) {
            assertTrue(body.x >= 0f)
            assertTrue(body.x + body.spec.width <= 220.1f)
            assertTrue(body.y + body.spec.height <= 360.1f)
        }
    }

    @Test fun fixedStepsAreIndependentOfFrameIntervalsAndPause() {
        val specs = listOf(body(0), body(1000, 95f))
        val frameByFrame = GravityPhysicsWorld(220f, 400f, 0L, specs)
        for (time in 0L..4_000L step 32) frameByFrame.advanceTo(time)
        val before = frameByFrame.bodies.map { listOf(it.x, it.y, it.vx, it.vy) }
        repeat(10) { frameByFrame.advanceTo(4_000) }
        assertEquals(before, frameByFrame.bodies.map { listOf(it.x, it.y, it.vx, it.vy) })
        val singleStep = GravityPhysicsWorld(220f, 400f, 0L, specs)
        singleStep.advanceTo(4_000)
        assertEquals(before, singleStep.bodies.map { listOf(it.x, it.y, it.vx, it.vy) })
    }

    @Test fun backwardAndLongForwardSeekRebuildBoundedly() {
        val world = GravityPhysicsWorld(220f, 400f, 0L,
            listOf(body(0), body(3_000), body(100_000)))
        world.advanceTo(105_000)
        assertTrue(world.bodies.all { it.visible })
        assertTrue(world.bodies.all { it.x.isFinite() && it.y.isFinite() })
        world.advanceTo(1_000)
        assertTrue(world.bodies[0].visible)
        assertFalse(world.bodies[1].visible)
        assertFalse(world.bodies[2].visible)
    }
}
