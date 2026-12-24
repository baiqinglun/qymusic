package com.qymusic.player.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 坐标以屏幕像素为单位，x/y 为卡片左上角；碰撞形状为文字纸片包围盒。 */
internal data class GravityBodySpec(
    val timeMs: Long,
    val width: Float,
    val height: Float,
    val spawnX: Float,
    val initialVx: Float = 0f,
    val initialAngle: Float = 0f,
)

internal class GravityBody internal constructor(val spec: GravityBodySpec) {
    var x = 0f
        internal set
    var y = 0f
        internal set
    var vx = 0f
        internal set
    var vy = 0f
        internal set
    var angle = 0f
        internal set
    var angularVelocity = 0f
        internal set
    var visible = false
        internal set
}

/** 固定步长、无外部依赖的矩形刚体世界；按播放时间推进，不创建后台动画时钟。 */
internal class GravityPhysicsWorld(
    private val width: Float,
    private val height: Float,
    private val lineStartMs: Long,
    specs: List<GravityBodySpec>,
) {
    val bodies = specs.map(::GravityBody)
    private val safeWidth = width.coerceAtLeast(1f)
    private val floor = (height * .90f).coerceAtLeast(1f)
    private val gravity = height.coerceAtLeast(1f) * 3.6f
    private var simulatedMs = lineStartMs
    private var initialized = false
    private var spawnTimes = LongArray(bodies.size)
    private val stepMs = 16L

    /** 同一时刻的重复调用是幂等的；跳播时最多重放最近六秒，避免长句卡顿。 */
    fun advanceTo(targetMs: Long) {
        val target = targetMs.coerceAtLeast(lineStartMs)
        if (!initialized || target < simulatedMs || target - simulatedMs > 2_000L) resetFor(target)
        spawnDue(simulatedMs)
        while (simulatedMs + stepMs <= target) {
            simulatedMs += stepMs
            spawnDue(simulatedMs)
            step(stepMs / 1000f)
        }
    }

    private fun resetFor(targetMs: Long) {
        simulatedMs = max(lineStartMs, targetMs - 6_000L)
        bodies.forEach { it.visible = false }
        var oldCount = 0
        spawnTimes = LongArray(bodies.size) { index ->
            val requested = bodies[index].spec.timeMs.coerceAtLeast(lineStartMs)
            if (requested < simulatedMs) {
                // 较早的词在回放窗口开始后错峰落下，防止跳播后瞬间重叠。
                val offset = oldCount++ * 55L
                min(simulatedMs + offset, targetMs)
            } else requested
        }
        initialized = true
    }

    private fun spawnDue(timeMs: Long) {
        bodies.forEachIndexed { index, body ->
            if (!body.visible && spawnTimes[index] <= timeMs) {
                body.x = body.spec.spawnX.coerceIn(0f, (safeWidth - body.spec.width).coerceAtLeast(0f))
                body.y = -body.spec.height
                body.vx = body.spec.initialVx
                body.vy = 0f
                body.angle = body.spec.initialAngle.coerceIn(-8f, 8f)
                body.angularVelocity = 0f
                body.visible = true
            }
        }
    }

    private fun step(dt: Float) {
        bodies.forEach { body ->
            if (body.visible) {
                body.vy += gravity * dt
                body.x += body.vx * dt
                body.y += body.vy * dt
                body.angle = (body.angle + body.angularVelocity * dt).coerceIn(-90f, 90f)
                if (abs(body.angle) >= 90f) body.angularVelocity = 0f
                body.angularVelocity *= .98f
                body.vx *= .997f
            }
        }
        // 多次迭代解开密集堆叠，墙和地面约束每次都参与求解。
        repeat(6) {
            bodies.forEach { if (it.visible) constrain(it) }
            for (i in bodies.indices) {
                val a = bodies[i]
                if (!a.visible) continue
                for (j in i + 1 until bodies.size) {
                    val b = bodies[j]
                    if (b.visible) resolve(a, b)
                }
            }
        }
        bodies.forEach { if (it.visible) constrain(it) }
        // 仅有边缘接触不代表稳定支撑：重心越过支撑边缘时施加滑落与翻转力矩。
        bodies.forEach { body -> if (body.visible) applyOverhang(body, dt) }
    }

    private fun applyOverhang(body: GravityBody, dt: Float) {
        val bottom = body.y + body.spec.height
        if (bottom >= floor - 1f) return
        var supportLeft = Float.POSITIVE_INFINITY
        var supportRight = Float.NEGATIVE_INFINITY
        val tolerance = (body.spec.height * .08f).coerceAtLeast(2f)
        for (other in bodies) {
            if (other === body || !other.visible || other.y <= body.y) continue
            if (abs(bottom - other.y) > tolerance) continue
            val left = max(body.x, other.x)
            val right = min(body.x + body.spec.width, other.x + other.spec.width)
            if (right > left + .1f) {
                supportLeft = min(supportLeft, left)
                supportRight = max(supportRight, right)
            }
        }
        if (supportLeft > supportRight) return
        val center = body.x + body.spec.width / 2f
        val signedOverhang = when {
            center < supportLeft -> center - supportLeft
            center > supportRight -> center - supportRight
            else -> return
        }
        val imbalance = (abs(signedOverhang) / (body.spec.width / 2f).coerceAtLeast(1f))
            .coerceIn(0f, 1f)
        val direction = if (signedOverhang < 0f) -1f else 1f
        body.vx += direction * gravity * (.16f + .65f * imbalance) * dt
        body.angularVelocity = (body.angularVelocity + direction * (90f + 260f * imbalance) * dt)
            .coerceIn(-180f, 180f)
    }

    private fun constrain(body: GravityBody) {
        val right = (safeWidth - body.spec.width).coerceAtLeast(0f)
        if (body.x < 0f) { body.x = 0f; if (body.vx < 0f) body.vx *= -.18f }
        if (body.x > right) { body.x = right; if (body.vx > 0f) body.vx *= -.18f }
        val groundY = (floor - body.spec.height).coerceAtLeast(0f)
        if (body.y > groundY) {
            body.y = groundY
            if (body.vy > 0f) body.vy = if (body.vy > gravity * .12f) -body.vy * .12f else 0f
            body.vx *= .9f
            body.angularVelocity *= .75f
        }
    }

    private fun resolve(a: GravityBody, b: GravityBody) {
        val dx = (b.x + b.spec.width / 2f) - (a.x + a.spec.width / 2f)
        val dy = (b.y + b.spec.height / 2f) - (a.y + a.spec.height / 2f)
        val overlapX = (a.spec.width + b.spec.width) / 2f - abs(dx)
        val overlapY = (a.spec.height + b.spec.height) / 2f - abs(dy)
        if (overlapX <= 0f || overlapY <= 0f) return
        val nx: Float
        val ny: Float
        val penetration: Float
        if (overlapX < overlapY) {
            nx = if (dx >= 0f) 1f else -1f; ny = 0f; penetration = overlapX
        } else {
            nx = 0f; ny = if (dy >= 0f) 1f else -1f; penetration = overlapY
        }
        val move = (penetration + .01f) * .5f
        a.x -= nx * move; a.y -= ny * move
        b.x += nx * move; b.y += ny * move
        val relativeSpeed = (b.vx - a.vx) * nx + (b.vy - a.vy) * ny
        if (relativeSpeed < 0f) {
            val restitution = if (relativeSpeed < -gravity * .12f) .12f else 0f
            val impulse = -(1f + restitution) * relativeSpeed / 2f
            a.vx -= impulse * nx; a.vy -= impulse * ny
            b.vx += impulse * nx; b.vy += impulse * ny
            if (ny != 0f) {
                a.vx *= .96f; b.vx *= .96f
                val torque = (dx / ((a.spec.width + b.spec.width) / 2f).coerceAtLeast(1f)) *
                    (-relativeSpeed / gravity.coerceAtLeast(1f)) * 18f
                a.angularVelocity = (a.angularVelocity - torque).coerceIn(-180f, 180f)
                b.angularVelocity = (b.angularVelocity + torque).coerceIn(-180f, 180f)
            }
        }
    }
}
