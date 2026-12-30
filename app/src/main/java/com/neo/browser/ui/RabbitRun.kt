package com.neo.browser.ui

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Positions are fractions of the available track so a resize keeps the rabbit on screen. */
internal class RabbitRun(
    private val start: Float,
    trackDp: Float,
    random: Random = Random.Default
) {
    // Finish on either side of the engine pill, never behind it.
    private val side = random.nextFloat() * 0.28f + 0.035f
    private val candidate = if (random.nextBoolean()) side else 1f - side
    val target = if (abs(candidate - start) < 0.14f) 1f - candidate else candidate
    val facingRight = target > start
    private val hops = (abs(target - start) * trackDp / 44f).roundToInt().coerceAtLeast(1)
    private val hopMs = random.nextLong(235L, 315L)
    val durationMs = hops * hopMs

    var position = start
        private set
    var lift = 0f
        private set
    var pose = 0
        private set

    fun advance(elapsedMs: Long) {
        if (elapsedMs >= durationMs) {
            position = target
            lift = 0f
            pose = 0
            return
        }
        // A short crouch followed by a parabolic bound.
        val t = elapsedMs.toFloat() / hopMs
        val phase = ((t % 1f - 0.14f) / 0.86f).coerceAtLeast(0f)
        position = start + (target - start) * (t.toInt() + phase) / hops
        lift = 4f * phase * (1f - phase)
        pose = when {
            phase < 0.15f -> 1
            phase < 0.72f -> 2
            else -> 3
        }
    }
}
