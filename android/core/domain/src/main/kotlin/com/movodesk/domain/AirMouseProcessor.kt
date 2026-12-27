package com.movodesk.domain

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

data class AirMouseConfig(
    val sensitivity: Float = 950.0f,
    val baseSmoothingAlpha: Float = 0.35f,
    val deadZoneRadPerSec: Float = 0.028f,
    val maxAngularRateRadPerSec: Float = 6.0f,
    val curveExponent: Float = 1.38f,
    val rotationDegrees: Int = 0,
    val invertX: Boolean = false,
    val invertY: Boolean = false
)

/**
 * Pure JVM IMU orientation-delta processor for Magic Remote-style air mouse control.
 *
 * Pipeline:
 * 1. Orientation-aware axis mapping (phone display rotation + invert toggles)
 * 2. Spike clamping & dt clamping
 * 3. Slow idle bias estimation (suppresses steady gyro drift at rest)
 * 4. Dynamic dead-zone cutoff
 * 5. Adaptive low-pass smoothing (steady when slow, responsive on quick flicks)
 * 6. Non-linear sensitivity curve
 * 7. Sub-pixel accumulation via PointerDeltaCoalescer (emits isAirMouse = true)
 */
class AirMouseProcessor(
    private val coalescer: PointerDeltaCoalescer = PointerDeltaCoalescer()
) {
    private var biasX = 0.0
    private var biasY = 0.0
    private var filteredX = 0.0
    private var filteredY = 0.0

    fun processGyroSample(
        wx: Float,
        wy: Float,
        wz: Float,
        dtSeconds: Float,
        config: AirMouseConfig
    ): CoalescedDelta? {
        if (dtSeconds <= 0f || dtSeconds.isNaN()) {
            return null
        }
        val safeDt = dtSeconds.coerceAtMost(MAX_DT_SECONDS)

        // Map phone gyroscope axes to screen (yaw -> X, pitch -> Y) accounting for display rotation.
        val (mappedX, mappedY) = mapAxes(wx, wy, wz, config.rotationDegrees)
        var rateX = if (config.invertX) -mappedX else mappedX
        var rateY = if (config.invertY) -mappedY else mappedY

        // Clamp spikes from impacts or sensor glitches.
        val maxRate = config.maxAngularRateRadPerSec.toDouble()
        rateX = rateX.coerceIn(-maxRate, maxRate)
        rateY = rateY.coerceIn(-maxRate, maxRate)

        // Slowly learn residual gyro bias while device is nearly stationary.
        val idleThreshold = config.deadZoneRadPerSec * 0.9f
        val correctedX = rateX - biasX
        val correctedY = rateY - biasY
        if (abs(correctedX) < idleThreshold && abs(correctedY) < idleThreshold) {
            biasX += BIAS_LEARN_ALPHA * (rateX - biasX)
            biasY += BIAS_LEARN_ALPHA * (rateY - biasY)
        }

        // Dynamic dead-zone cutoff to eliminate rest jitter.
        val dzX = applyDeadZone(rateX - biasX, config.deadZoneRadPerSec)
        val dzY = applyDeadZone(rateY - biasY, config.deadZoneRadPerSec)

        // Precision EMA smoothing: silky-steady for small movements, near-instant on quick flicks.
        val speed = maxOf(abs(dzX), abs(dzY))
        val adaptiveAlpha = (config.baseSmoothingAlpha + (speed / maxRate) * 0.72)
            .coerceIn(0.22, 0.97)
        filteredX += adaptiveAlpha * (dzX - filteredX)
        filteredY += adaptiveAlpha * (dzY - filteredY)

        if (abs(filteredX) < 1e-4 && abs(filteredY) < 1e-4) {
            filteredX = 0.0
            filteredY = 0.0
            return null
        }

        // Non-linear sensitivity curve for precision at low speed + reach at high speed.
        val curvedX = applyCurve(filteredX, config.curveExponent)
        val curvedY = applyCurve(filteredY, config.curveExponent)

        val rawDx = (curvedX * config.sensitivity * safeDt).toFloat()
        val rawDy = (curvedY * config.sensitivity * safeDt).toFloat()

        coalescer.add(rawDx, rawDy, sensitivity = 1.0f)
        return coalescer.drain()
    }

    /**
     * Instantly clears filter memory and sub-pixel accumulator (Magic Remote recenter).
     */
    fun recenter() {
        filteredX = 0.0
        filteredY = 0.0
        coalescer.reset()
    }

    /**
     * Resets both filter memory and learned idle bias.
     */
    fun resetCalibration() {
        biasX = 0.0
        biasY = 0.0
        recenter()
    }

    private fun mapAxes(wx: Float, wy: Float, wz: Float, rotationDegrees: Int): Pair<Double, Double> {
        // Android portrait upright pointing at screen:
        //   yaw left/right rotates around Z (or Y depending on tilt); standard air-mouse grip uses -wz for X, -wx for Y.
        return when ((rotationDegrees % 360 + 360) % 360) {
            90 -> (-wy).toDouble() to (-wz).toDouble()
            180 -> wz.toDouble() to wx.toDouble()
            270 -> wy.toDouble() to wz.toDouble()
            else -> (-wz).toDouble() to (-wx).toDouble()
        }
    }

    private fun applyDeadZone(value: Double, deadZone: Float): Double =
        if (abs(value) <= deadZone) 0.0 else value - sign(value) * deadZone

    private fun applyCurve(value: Double, exponent: Float): Double =
        sign(value) * abs(value).pow(exponent.toDouble())

    private companion object {
        const val MAX_DT_SECONDS = 0.05f
        const val BIAS_LEARN_ALPHA = 0.05
    }
}
