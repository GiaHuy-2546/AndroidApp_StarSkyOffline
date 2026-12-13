package com.starsky.offline

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.asin

data class PhoneSkyPose(
    val latDeg: Double,
    val lonDeg: Double,
    val heightM: Double,
    val utcMillis: Long,
    val rotationMatrix: FloatArray,
    val cameraAzimuthDeg: Float,
    val cameraAltitudeDeg: Float,
    val cameraRollDeg: Float
)

/**
 * Reads offline GPS (lat, lon, height), Rotation Vector (orientation/tilt/roll),
 * and rear camera horizontal FOV from Android hardware.
 */
class PhoneSensorHelper(
    context: Context,
    private val onPoseUpdated: (PhoneSkyPose) -> Unit
) : SensorEventListener, LocationListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private val rotationMatrix = FloatArray(9).apply {
        this[0] = 1f; this[4] = 1f; this[8] = 1f
    }
    private var latDeg = 10.8231
    private var lonDeg = 106.6297
    private var heightM = 10.0

    @SuppressLint("MissingPermission")
    fun start(hasFineLocation: Boolean, hasCoarseLocation: Boolean) {
        try {
            val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                ?: sensorManager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
            rotSensor?.let { sensor ->
                sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
            }
        } catch (_: Exception) {
        }

        val providers = buildList {
            if (hasFineLocation) add(LocationManager.GPS_PROVIDER)
            if (hasFineLocation || hasCoarseLocation) add(LocationManager.NETWORK_PROVIDER)
        }
        for (provider in providers) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.getLastKnownLocation(provider)?.let(::onLocationChanged)
                    locationManager.requestLocationUpdates(provider, 2000L, 5f, this)
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        try {
            sensorManager.unregisterListener(this)
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }
    }

    /** Compute horizontal FOV (degrees) of the primary rear camera. */
    fun getRearCameraHorizontalFovDeg(fallbackDeg: Double = 65.0): Double {
        return try {
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: continue
                val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
                if (focalLengths.isNotEmpty() && sensorSize.width > 0f) {
                    val f = focalLengths[0].toDouble()
                    val w = sensorSize.width.toDouble()
                    return Math.toDegrees(2.0 * atan(w / (2.0 * f)))
                }
            }
            fallbackDeg
        } catch (_: Exception) {
            fallbackDeg
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR
        ) return
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

        // Rear camera optical axis is -Z_device in ENU: (-R[2], -R[5], -R[8])
        val east = -rotationMatrix[2].toDouble()
        val north = -rotationMatrix[5].toDouble()
        val up = -rotationMatrix[8].toDouble()

        var azDeg = Math.toDegrees(atan2(east, north)).toFloat()
        if (azDeg < 0f) azDeg += 360f
        val altDeg = Math.toDegrees(asin(up.coerceIn(-1.0, 1.0))).toFloat()
        val rollDeg = Math.toDegrees(atan2(-rotationMatrix[6].toDouble(), rotationMatrix[7].toDouble())).toFloat()

        onPoseUpdated(
            PhoneSkyPose(
                latDeg = latDeg,
                lonDeg = lonDeg,
                heightM = heightM,
                utcMillis = System.currentTimeMillis(),
                rotationMatrix = rotationMatrix.copyOf(),
                cameraAzimuthDeg = azDeg,
                cameraAltitudeDeg = altDeg,
                cameraRollDeg = rollDeg
            )
        )
    }

    override fun onLocationChanged(location: Location) {
        latDeg = location.latitude
        lonDeg = location.longitude
        heightM = location.altitude
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
}
