package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AirMouseProcessorTest {
    @Test
    fun deadZone_suppressesRestJitter() {
        val processor = AirMouseProcessor()
        val config = AirMouseConfig(deadZoneRadPerSec = 0.04f)

        repeat(30) {
            val delta = processor.processGyroSample(
                wx = 0.01f,
                wy = 0.005f,
                wz = -0.02f,
                dtSeconds = 0.016f,
                config = config
            )
            assertNull(delta)
        }
    }

    @Test
    fun idleBiasCalibration_suppressesConstantDrift() {
        val processor = AirMouseProcessor()
        val config = AirMouseConfig(deadZoneRadPerSec = 0.035f)

        // Feed steady tiny drift below idle threshold; processor learns bias without moving cursor.
        repeat(80) {
            val delta = processor.processGyroSample(
                wx = 0.02f,
                wy = 0f,
                wz = -0.025f,
                dtSeconds = 0.016f,
                config = config
            )
            assertNull(delta)
        }
    }

    @Test
    fun spikeClamping_limitsExtremeOutlierDelta() {
        val processor = AirMouseProcessor()
        val config = AirMouseConfig(
            sensitivity = 100f,
            baseSmoothingAlpha = 0.9f,
            maxAngularRateRadPerSec = 5.0f,
            curveExponent = 1.0f
        )

        val clamped = processor.processGyroSample(
            wx = 0f,
            wy = 0f,
            wz = -500f, // Extreme glitch spike
            dtSeconds = 0.016f,
            config = config
        )
        assertNotNull(clamped)
        // With maxRate=5.0, sensitivity=100, dt=0.016, max possible dx is strictly < 20 pixels.
        assertTrue("Expected clamped delta < 20, got ${clamped!!.dx}", abs(clamped.dx.toInt()) < 20)
    }

    @Test
    fun invertAndRecenter_behaveDeterministically() {
        val processor = AirMouseProcessor()
        val normalCfg = AirMouseConfig(sensitivity = 400f, curveExponent = 1.0f, invertX = false)
        val invertedCfg = normalCfg.copy(invertX = true)

        val d1 = processor.processGyroSample(0f, 0f, -1.0f, 0.016f, normalCfg)
        assertNotNull(d1)
        assertTrue("Expected positive dx for -wz", d1!!.dx > 0)

        processor.recenter()
        val d2 = processor.processGyroSample(0f, 0f, -1.0f, 0.016f, invertedCfg)
        assertNotNull(d2)
        assertEquals((-d1.dx).toShort(), d2!!.dx)
    }
}
