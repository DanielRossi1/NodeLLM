package nodellm.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nodellm.gateway.SensorDeclaration
import nodellm.gateway.SensorKind
import nodellm.gateway.SensorReading
import nodellm.gateway.SensorsSource

/**
 * One fresh reading of each sensor kind the phone has. Streaming sensors are registered together on a private background
 * thread and always unregistered; the wait for their first events is bounded (1.5 s), so a sensor that never reports is
 * answered as present without a reading instead of hanging the tool. Trigger sensors are only checked for presence, and
 * the compass heading is derived from the accelerometer and magnetic field once both have reported. No permission is needed.
 */
internal class AndroidSensorsSource(private val context: Context) : SensorsSource {
    override fun read(): List<SensorReading> {
        val manager = manager() ?: return SensorKind.entries.map { unavailable(it) }
        val sensors: Map<SensorKind, Sensor?> = SensorKind.entries.associateWith { kind -> typeOf(kind)?.let { manager.getDefaultSensor(it) } }
        val streamed: Map<Sensor, SensorKind> = sensors.mapNotNull { (kind, sensor) -> if (sensor != null && kind.streams) sensor to kind else null }.toMap()
        val values = ConcurrentHashMap<SensorKind, List<Double>>()
        val pending = CountDownLatch(streamed.size)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val kind = streamed[event.sensor] ?: return
                val wanted = kind.valueNames.size
                if (event.values.size < wanted) return
                if (values.putIfAbsent(kind, event.values.take(wanted).map { it.toDouble() }) == null) pending.countDown()
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        val thread = HandlerThread("nodellm-sensors").also { it.start() }
        try {
            val handler = Handler(thread.looper)
            streamed.keys.forEach { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, handler) }
            if (streamed.isNotEmpty()) pending.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)
        } finally {
            manager.unregisterListener(listener)
            thread.quitSafely()
        }
        val compassPresent = sensors[SensorKind.ACCELEROMETER] != null && sensors[SensorKind.MAGNETIC_FIELD] != null
        return SensorKind.entries.map { kind ->
            when {
                kind == SensorKind.COMPASS_HEADING ->
                    if (compassPresent) SensorReading(kind, compassHeading(values[SensorKind.ACCELEROMETER], values[SensorKind.MAGNETIC_FIELD]), true)
                    else unavailable(kind)
                sensors[kind] == null -> unavailable(kind)
                else -> SensorReading(kind, values[kind].orEmpty(), true, sensors.getValue(kind)?.maximumRange?.toDouble())
            }
        }
    }

    /** Every sensor the device declares, unfiltered: the tool deduplicates and caps the list. */
    override fun declared(): List<SensorDeclaration> {
        val manager = manager() ?: return emptyList()
        return manager.getSensorList(Sensor.TYPE_ALL).map { SensorDeclaration(it.name.orEmpty(), it.vendor.orEmpty(), it.stringType.orEmpty()) }
    }

    private fun manager(): SensorManager? = context.getSystemService(SensorManager::class.java)

    private fun unavailable(kind: SensorKind) = SensorReading(kind, emptyList(), false)

    /** Azimuth in degrees from magnetic north, 0 to 360, from one accelerometer and one magnetic reading; empty when the platform cannot resolve it. */
    private fun compassHeading(accelerometer: List<Double>?, magnetic: List<Double>?): List<Double> {
        if (accelerometer == null || magnetic == null) return emptyList()
        val rotation = FloatArray(9)
        if (!SensorManager.getRotationMatrix(rotation, null, accelerometer.map { it.toFloat() }.toFloatArray(), magnetic.map { it.toFloat() }.toFloatArray())) return emptyList()
        val orientation = FloatArray(3)
        SensorManager.getOrientation(rotation, orientation)
        val degrees = Math.toDegrees(orientation[0].toDouble())
        return listOf(((degrees % 360.0) + 360.0) % 360.0)
    }

    /** Streaming sensors have values to wait for; the compass is derived and significant motion is a trigger. */
    private val SensorKind.streams: Boolean
        get() = this != SensorKind.COMPASS_HEADING && this != SensorKind.SIGNIFICANT_MOTION

    private fun typeOf(kind: SensorKind): Int? = when (kind) {
        SensorKind.AMBIENT_LIGHT -> Sensor.TYPE_LIGHT
        SensorKind.PRESSURE -> Sensor.TYPE_PRESSURE
        SensorKind.PROXIMITY -> Sensor.TYPE_PROXIMITY
        SensorKind.ACCELEROMETER -> Sensor.TYPE_ACCELEROMETER
        SensorKind.AMBIENT_TEMPERATURE -> Sensor.TYPE_AMBIENT_TEMPERATURE
        SensorKind.RELATIVE_HUMIDITY -> Sensor.TYPE_RELATIVE_HUMIDITY
        SensorKind.GYROSCOPE -> Sensor.TYPE_GYROSCOPE
        SensorKind.MAGNETIC_FIELD -> Sensor.TYPE_MAGNETIC_FIELD
        SensorKind.COMPASS_HEADING -> null
        SensorKind.GRAVITY -> Sensor.TYPE_GRAVITY
        SensorKind.LINEAR_ACCELERATION -> Sensor.TYPE_LINEAR_ACCELERATION
        SensorKind.ROTATION_VECTOR -> Sensor.TYPE_ROTATION_VECTOR
        SensorKind.SIGNIFICANT_MOTION -> Sensor.TYPE_SIGNIFICANT_MOTION
    }

    private companion object { const val WAIT_MILLIS = 1_500L }
}
