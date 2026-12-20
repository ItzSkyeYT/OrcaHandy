package dev.skye.orcahandy.cam

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.util.Log
import dev.skye.orcahandy.camcore.CamTurn

/**
 * Which way up the phone sits in its mount, so its picture can be turned upright. A camera without a rotate-and-crop
 * mode can't turn its own picture, so the turn is told to OrcaHandy with the status, and the timelapse videos made
 * here are turned.
 * A reading has to hold for [HOLD_MS] before the turn changes: a hand fitting the phone doesn't flip it back and forth.
 * The accelerometer costs next to nothing (batched, a few readings a second, and the phone is on its charger).
 */
object CamTilt {
    private const val TAG = "CamTilt"
    private const val HOLD_MS = 3_000L

    /** Degrees clockwise to turn the picture upright: 0, 90, 180 or 270. */
    @Volatile var rotation: Int = 0
        private set

    private var manager: SensorManager? = null
    private var sensorOrientation = 90
    private var candidate: Int? = null
    private var candidateSince = 0L

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val device = CamTurn.deviceOrientation(event.values[0], event.values[1], event.values[2]) ?: return
            val turn = CamTurn.pictureTurn(sensorOrientation, device)
            val now = SystemClock.elapsedRealtime()
            if (turn != candidate) {
                candidate = turn
                candidateSince = now
                return
            }
            if (turn != rotation && now - candidateSince >= HOLD_MS) {
                Log.i(TAG, "the picture is turned $turn° now (the phone at $device°, its camera at $sensorOrientation°; was $rotation°)")
                rotation = turn
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start(context: Context) {
        if (manager != null) return
        sensorOrientation = backCameraOrientation(context) ?: 90
        val sensors = context.getSystemService(SensorManager::class.java) ?: return
        val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: run {
            Log.w(TAG, "no accelerometer: the picture isn't turned")
            return
        }
        manager = sensors
        sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_NORMAL, 2_000_000)
        Log.i(TAG, "watching which way up the phone sits (its back camera at $sensorOrientation°)")
    }

    fun stop() {
        manager?.unregisterListener(listener)
        manager = null
    }

    private fun backCameraOrientation(context: Context): Int? = runCatching {
        val cameras = context.getSystemService(CameraManager::class.java) ?: return null
        cameras.cameraIdList.firstNotNullOfOrNull { id ->
            val c = cameras.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.SENSOR_ORIENTATION)?.takeIf { c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        }
    }.getOrNull()
}
