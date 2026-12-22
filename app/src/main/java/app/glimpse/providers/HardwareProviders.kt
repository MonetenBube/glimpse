package app.glimpse.providers

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.plural
import app.glimpse.model.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/** Takes one sample from each requested sensor, waiting at most [timeoutMs]. */
object SensorReader {
    private val handler: Handler by lazy {
        Handler(HandlerThread("glimpse-sensors").apply { start() }.looper)
    }

    suspend fun read(sm: SensorManager, types: List<Int>, timeoutMs: Long): Map<Int, FloatArray> {
        val sensors = types.mapNotNull { sm.getDefaultSensor(it) }
        if (sensors.isEmpty()) return emptyMap()
        val result = ConcurrentHashMap<Int, FloatArray>()
        val done = CompletableDeferred<Unit>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                result.putIfAbsent(event.sensor.type, event.values.clone())
                if (result.size >= sensors.size) done.complete(Unit)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.forEach { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME, handler) }
        try {
            withTimeoutOrNull(timeoutMs) { done.await() }
        } finally {
            sm.unregisterListener(listener)
        }
        return result
    }
}

object SensorsProvider : SignalProvider {
    override val category = SignalCategory.SENSORS

    override suspend fun collect(ctx: Context): List<Signal> {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val all = sm.getSensorList(Sensor.TYPE_ALL)
        val readings = SensorReader.read(
            sm,
            listOf(
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD,
                Sensor.TYPE_LIGHT, Sensor.TYPE_PROXIMITY, Sensor.TYPE_PRESSURE,
            ),
            timeoutMs = 400,
        )
        val noun = Device.noun
        val xyz = listOf("X", "Y", "Z")
        return buildSignals(category) {
            axis("accel", str(R.string.hw_sensors_accel_name), str(R.string.hw_sensors_accel_why, noun), xyz, readings[Sensor.TYPE_ACCELEROMETER])
            axis("gyro", str(R.string.hw_sensors_gyro_name), str(R.string.hw_sensors_gyro_why), xyz, readings[Sensor.TYPE_GYROSCOPE], "%.4f")
            axis("mag", str(R.string.hw_sensors_mag_name), str(R.string.hw_sensors_mag_why, noun), xyz, readings[Sensor.TYPE_MAGNETIC_FIELD], "%.1f")
            readings[Sensor.TYPE_PRESSURE]?.let { p ->
                add("pressure", str(R.string.hw_sensors_pressure_name), str(R.string.hw_sensors_pressure_why)) {
                    val altitude = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, p[0])
                    str(R.string.hw_sensors_pressure_value, Fmt.num("%.2f", p[0]), Fmt.num("%.0f", altitude))
                }
            }
            readings[Sensor.TYPE_LIGHT]?.let { l ->
                add("light", str(R.string.hw_sensors_light_name), str(R.string.hw_sensors_light_why)) { Fmt.num("%.0f lux", l[0]) }
            }
            readings[Sensor.TYPE_PROXIMITY]?.let { p ->
                add("proximity", str(R.string.hw_sensors_proximity_name), str(R.string.hw_sensors_proximity_why)) { Fmt.num("%.1f cm", p[0]) }
            }
            add("count", str(R.string.hw_sensors_count_name), str(R.string.hw_sensors_count_why, noun)) { all.size }
            pairs("inventory", str(R.string.hw_sensors_inventory_name), str(R.string.hw_sensors_inventory_why)) {
                all.map { it.name to it.vendor }
            }
            pairs("specs", str(R.string.hw_sensors_specs_name), str(R.string.hw_sensors_specs_why)) {
                listOfNotNull(
                    sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                        str(R.string.hw_sensors_specs_accel_label) to
                            str(R.string.hw_sensors_specs_accel_value, Fmt.num("%.1f", it.maximumRange), Fmt.num("%.5f", it.resolution))
                    },
                    sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
                        str(R.string.hw_sensors_specs_gyro_label) to
                            str(R.string.hw_sensors_specs_gyro_value, Fmt.num("%.1f", it.maximumRange), Fmt.num("%.6f", it.resolution))
                    },
                    sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
                        str(R.string.hw_sensors_specs_mag_label) to
                            str(R.string.hw_sensors_specs_mag_value, Fmt.num("%.0f", it.maximumRange), Fmt.num("%.4f", it.resolution))
                    },
                )
            }
        }
    }
}

object ActivityProvider : SignalProvider {
    override val category = SignalCategory.ACTIVITY

    override suspend fun collect(ctx: Context): List<Signal> {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val noun = Device.noun
        val counter = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val steps = if (counter != null) {
            SensorReader.read(sm, listOf(Sensor.TYPE_STEP_COUNTER), 1500)[Sensor.TYPE_STEP_COUNTER]?.get(0)?.toLong()
        } else {
            null
        }
        val uptime = SystemClock.elapsedRealtime()
        return buildSignals(category) {
            if (counter == null) {
                add("steps", str(R.string.hw_activity_steps_absent_name), str(R.string.hw_activity_steps_absent_why, noun)) {
                    str(R.string.common_not_present)
                }
            } else {
                add("steps", str(R.string.hw_activity_steps_name), str(R.string.hw_activity_steps_why, noun)) {
                    steps?.let { "%,d".format(it) } ?: str(R.string.hw_activity_steps_no_reading_value)
                }
                add("window", str(R.string.hw_activity_window_name), str(R.string.hw_activity_window_why)) { Fmt.duration(uptime, 3) }
                if (steps != null && uptime > 3_600_000) {
                    add("perDay", str(R.string.hw_activity_per_day_name), str(R.string.hw_activity_per_day_why)) {
                        val perDay = (steps / (uptime / 86_400_000.0)).roundToLong()
                        plural(
                            R.plurals.hw_activity_per_day_value,
                            perDay.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                            "%,d".format(perDay),
                        )
                    }
                }
            }
            pairs("sensors", str(R.string.hw_activity_sensors_name), str(R.string.hw_activity_sensors_why)) {
                listOf(
                    str(R.string.hw_activity_sensors_step_counter_label) to (counter != null),
                    str(R.string.hw_activity_sensors_step_detector_label) to (sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null),
                    str(R.string.hw_activity_sensors_sig_motion_label) to (sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) != null),
                    str(R.string.hw_activity_sensors_heart_rate_label) to (sm.getDefaultSensor(Sensor.TYPE_HEART_RATE) != null),
                )
            }
        }
    }
}

object CamerasProvider : SignalProvider {
    override val category = SignalCategory.CAMERAS

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val ids = cm.cameraIdList
        add("count", str(R.string.hw_cameras_count_name), str(R.string.hw_cameras_count_why)) {
            ids.size
        }
        for (id in ids) {
            val c = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val nameRes = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_FRONT -> R.string.hw_cameras_camera_front_name
                CameraCharacteristics.LENS_FACING_BACK -> R.string.hw_cameras_camera_back_name
                CameraCharacteristics.LENS_FACING_EXTERNAL -> R.string.hw_cameras_camera_external_name
                else -> R.string.hw_cameras_camera_unknown_name
            }
            pairs("camera.$id", str(nameRes, id), str(R.string.hw_cameras_camera_why)) {
                val px = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                listOf(
                    str(R.string.hw_cameras_camera_resolution_label) to px?.let { Fmt.num("%d × %d (%.1f MP)", it.width, it.height, it.width * it.height / 1e6) },
                    str(R.string.hw_cameras_camera_sensor_size_label) to c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { Fmt.num("%.2f × %.2f mm", it.width, it.height) },
                    str(R.string.hw_cameras_camera_focal_lengths_label) to c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString { Fmt.num("%.2f mm", it) },
                    str(R.string.hw_cameras_camera_apertures_label) to c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.joinToString { Fmt.num("f/%.2f", it) },
                    str(R.string.hw_cameras_camera_closest_focus_label) to c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                        ?.takeIf { it > 0 }?.let { Fmt.num("%.1f cm", 100 / it) },
                    str(R.string.hw_cameras_camera_flash_label) to c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE),
                    str(R.string.hw_cameras_camera_mounted_at_label) to c.get(CameraCharacteristics.SENSOR_ORIENTATION)?.let { "$it°" },
                    str(R.string.hw_cameras_camera_support_level_label) to when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> str(R.string.hw_cameras_camera_level_legacy_value)
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> str(R.string.hw_cameras_camera_level_limited_value)
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> str(R.string.hw_cameras_camera_level_full_value)
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> str(R.string.hw_cameras_camera_level_3_value)
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> str(R.string.hw_cameras_camera_level_external_value)
                        else -> null
                    },
                    str(R.string.hw_cameras_camera_combines_label) to if (Build.VERSION.SDK_INT >= 28) {
                        c.physicalCameraIds.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** Reads GPU strings through a throwaway off-screen OpenGL ES context. */
object GlInfo {
    data class Info(
        val vendor: String?,
        val renderer: String?,
        val version: String?,
        val glsl: String?,
        val eglVendor: String?,
        val eglVersion: String?,
        val extensions: List<String>,
        /** Label string resource to value. Labels are looked up when shown, so the cache follows language changes. */
        val limits: List<Pair<Int, Any?>>,
    )

    @Volatile
    private var cached: Info? = null

    fun query(): Info? {
        cached?.let { return it }
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
        val config = configs[0] ?: return null
        val context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        if (context == EGL14.EGL_NO_CONTEXT) return null
        val surface = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        try {
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
            fun int(name: Int): Int = IntArray(1).also { GLES20.glGetIntegerv(name, it, 0) }[0]
            val info = Info(
                vendor = GLES20.glGetString(GLES20.GL_VENDOR),
                renderer = GLES20.glGetString(GLES20.GL_RENDERER),
                version = GLES20.glGetString(GLES20.GL_VERSION),
                glsl = GLES20.glGetString(GLES20.GL_SHADING_LANGUAGE_VERSION),
                eglVendor = EGL14.eglQueryString(display, EGL14.EGL_VENDOR),
                eglVersion = EGL14.eglQueryString(display, EGL14.EGL_VERSION),
                extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS)
                    ?.split(' ')?.filter { it.isNotBlank() }?.sorted().orEmpty(),
                limits = listOf(
                    R.string.hw_graphics_limits_texture_size_label to int(GLES20.GL_MAX_TEXTURE_SIZE),
                    R.string.hw_graphics_limits_renderbuffer_label to int(GLES20.GL_MAX_RENDERBUFFER_SIZE),
                    R.string.hw_graphics_limits_texture_units_label to int(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS),
                    R.string.hw_graphics_limits_vertex_attribs_label to int(GLES20.GL_MAX_VERTEX_ATTRIBS),
                    R.string.hw_graphics_limits_vertex_uniforms_label to int(GLES20.GL_MAX_VERTEX_UNIFORM_VECTORS),
                    R.string.hw_graphics_limits_fragment_uniforms_label to int(GLES20.GL_MAX_FRAGMENT_UNIFORM_VECTORS),
                    R.string.hw_graphics_limits_varyings_label to int(GLES20.GL_MAX_VARYING_VECTORS),
                ),
            )
            cached = info
            return info
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
        }
    }
}

object GraphicsProvider : SignalProvider {
    override val category = SignalCategory.GRAPHICS

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val gl = runCatching { GlInfo.query() }.getOrNull()
        val pm = ctx.packageManager
        add("renderer", str(R.string.hw_graphics_renderer_name), str(R.string.hw_graphics_renderer_why)) { gl?.renderer }
        add("vendor", str(R.string.hw_graphics_vendor_name), str(R.string.hw_graphics_vendor_why)) { gl?.vendor }
        add("driver", str(R.string.hw_graphics_driver_name), str(R.string.hw_graphics_driver_why)) { gl?.version }
        add("glsl", str(R.string.hw_graphics_glsl_name), str(R.string.hw_graphics_glsl_why)) { gl?.glsl }
        pairs("egl", "EGL", str(R.string.hw_graphics_egl_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.hw_graphics_egl_vendor_label) to gl?.eglVendor,
                str(R.string.hw_graphics_egl_version_label) to gl?.eglVersion,
            )
        }
        add("glesFeature", str(R.string.hw_graphics_gles_feature_name), str(R.string.hw_graphics_gles_feature_why)) {
            ctx.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.glEsVersion
        }
        add("vulkan", "Vulkan", str(R.string.hw_graphics_vulkan_why)) {
            val features = pm.systemAvailableFeatures
            val version = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
            val level = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }?.version
            if (version == null) {
                str(R.string.hw_graphics_vulkan_unsupported_value)
            } else {
                val number = "${version shr 22}.${(version shr 12) and 0x3ff}.${version and 0xfff}"
                level?.let { str(R.string.hw_graphics_vulkan_level_value, number, it) } ?: number
            }
        }
        pairs("limits", str(R.string.hw_graphics_limits_name), str(R.string.hw_graphics_limits_why)) {
            gl?.limits?.map { (label, value) -> str(label) to value }
        }
        tags("extensions", str(R.string.hw_graphics_extensions_name), str(R.string.hw_graphics_extensions_why)) { gl?.extensions }
    }
}
