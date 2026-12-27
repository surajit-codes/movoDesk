package com.movodesk.platform.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Reads calibrated gyroscope samples from Android SensorManager for air mouse control.
 * Never fabricates sensor data; exposes isAvailable honestly when hardware lacks a gyroscope.
 */
class AirMouseSensorReader(
    context: Context,
    private val onGyroSample: (wx: Float, wy: Float, wz: Float, dtSeconds: Float) -> Unit
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val isAvailable: Boolean = gyroSensor != null
    val sensorName: String = gyroSensor?.name ?: "No calibrated gyroscope available"

    private var lastTimestampNs: Long = 0L
    private var running = false

    fun start(): Boolean {
        val sensor = gyroSensor ?: return false
        if (running) return true
        lastTimestampNs = 0L
        running = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        return running
    }

    fun stop() {
        if (!running) return
        sensorManager.unregisterListener(this)
        running = false
        lastTimestampNs = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        val nowNs = event.timestamp
        if (lastTimestampNs == 0L) {
            lastTimestampNs = nowNs
            return
        }
        val dtSeconds = (nowNs - lastTimestampNs) / 1_000_000_000.0f
        lastTimestampNs = nowNs
        onGyroSample(event.values[0], event.values[1], event.values[2], dtSeconds)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Accuracy changes can be surfaced in a future diagnostic panel.
    }
}
