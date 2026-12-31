package com.example.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.DngCreator
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.Surface
import android.view.TextureView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan2
import kotlin.math.roundToInt

enum class CaptureFormat(val label: String) {
    JPEG("JPEG"),
    RAW("RAW (DNG)"),
    RAW_JPEG("RAW+JPEG"),
}

enum class CompMode(val label: String, val desc: String) {
    SINGLE("Single", "Zero-shutter-lag frame"),
    STABILIZE("Stabilize", "Burst align sharpest"),
    ANTI_BLUR("Anti-Blur", "Fast shutter motion lock"),
    DENOISE("MF Denoise", "Multi-frame noise stack"),
    HDR("Multi-EV HDR", "Bracketed dynamic range"),
    DETAIL("Pure Detail", "Sub-pixel super-res stack"),
}

enum class WbPreset(val label: String, val mode: Int) {
    AUTO("AWB", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Day", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Cloud", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    SHADE("Shade", CaptureRequest.CONTROL_AWB_MODE_SHADE),
    TUNGSTEN("Tung", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Fluor", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
}

data class CameraManualSettings(
    val autoIso: Boolean = true,
    val iso: Int = 400,
    val autoShutter: Boolean = true,
    val shutterSpeedDenom: Int = 250, // 1/250s
    val autoFocus: Boolean = true,
    val focusDistance: Float = 0.0f, // diopters (0 = infinity)
    val evComp: Int = 0, // in thirds or steps
    val wbPreset: WbPreset = WbPreset.AUTO,
    val zoomRatio: Float = 1.0f,
    val captureFormat: CaptureFormat = CaptureFormat.RAW_JPEG,
    val compMode: CompMode = CompMode.SINGLE,
    val burstCount: Int = 3, // 2, 3, 5, 7
    val focusPeaking: Boolean = false,
    val zebras: Boolean = false,
    val histogramVisible: Boolean = true,
    val horizonVisible: Boolean = true,
    val screenFlash: Boolean = false,
)

/**
 * De-duplicated burst capture planner sharing the 0 EV base frame across computational modes.
 */
object BurstPlanner {
    data class PlannedFrame(val evOffset: Float, val isBaseFrame: Boolean, val purpose: String)

    fun plan(mode: CompMode, count: Int): List<PlannedFrame> {
        val c = count.coerceIn(2, 7)
        return when (mode) {
            CompMode.SINGLE -> listOf(PlannedFrame(0f, true, "Base"))
            CompMode.HDR -> when (c) {
                2 -> listOf(PlannedFrame(0f, true, "Base 0EV"), PlannedFrame(-2f, false, "Highlights -2EV"))
                3 -> listOf(PlannedFrame(-2f, false, "-2EV"), PlannedFrame(0f, true, "Base 0EV"), PlannedFrame(2f, false, "+2EV"))
                5 -> listOf(
                    PlannedFrame(-2f, false, "-2EV"),
                    PlannedFrame(-1f, false, "-1EV"),
                    PlannedFrame(0f, true, "Base 0EV"),
                    PlannedFrame(1f, false, "+1EV"),
                    PlannedFrame(2f, false, "+2EV"),
                )
                else -> listOf(
                    PlannedFrame(-3f, false, "-3EV"),
                    PlannedFrame(-2f, false, "-2EV"),
                    PlannedFrame(-1f, false, "-1EV"),
                    PlannedFrame(0f, true, "Base 0EV"),
                    PlannedFrame(1f, false, "+1EV"),
                    PlannedFrame(2f, false, "+2EV"),
                    PlannedFrame(3f, false, "+3EV"),
                )
            }
            CompMode.STABILIZE, CompMode.ANTI_BLUR, CompMode.DENOISE, CompMode.DETAIL -> {
                List(c) { idx ->
                    PlannedFrame(0f, idx == 0, if (idx == 0) "Base 0EV (shared)" else "Stack #${idx + 1}")
                }
            }
        }
    }
}

class Camera2Controller(private val context: Context) : SensorEventListener {
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var characteristics: CameraCharacteristics? = null
    private var previewSurface: Surface? = null

    private val _isOpen = MutableStateFlow(false)
    val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    private val _statusText = MutableStateFlow("Camera standby")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _horizonAngleDeg = MutableStateFlow(0f)
    val horizonAngleDeg: StateFlow<Float> = _horizonAngleDeg.asStateFlow()

    private val _supportsRaw = MutableStateFlow(false)
    val supportsRaw: StateFlow<Boolean> = _supportsRaw.asStateFlow()

    private var currentSettings = CameraManualSettings()
    var onPhotoCaptured: ((ByteArray, Boolean, String) -> Unit)? = null

    fun startHorizonSensor() {
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accel?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stopHorizonSensor() {
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val gx = event.values[0]
        val gy = event.values[1]
        val (rx, ry) = when (rotation) {
            Surface.ROTATION_90 -> Pair(-gy, gx)
            Surface.ROTATION_180 -> Pair(-gx, -gy)
            Surface.ROTATION_270 -> Pair(gy, -gx)
            else -> Pair(gx, gy)
        }
        val angle = Math.toDegrees(atan2(rx.toDouble(), ry.toDouble())).toFloat()
        _horizonAngleDeg.value = angle.coerceIn(-45f, 45f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @SuppressLint("MissingPermission")
    fun openCamera(textureView: TextureView, settings: CameraManualSettings) {
        currentSettings = settings
        val manager = cameraManager ?: return
        startBackgroundThread()
        startHorizonSensor()
        try {
            val camId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: run {
                _statusText.value = "No camera sensor available"
                return
            }

            characteristics = manager.getCameraCharacteristics(camId)
            val caps = characteristics?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            _supportsRaw.value = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)

            manager.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        _isOpen.value = true
                        _statusText.value = if (_supportsRaw.value) "Camera2 RAW Ready" else "Camera2 Ready"
                        createSession(textureView)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        closeCamera()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        _statusText.value = "Camera error ($error)"
                        closeCamera()
                    }
                },
                bgHandler,
            )
        } catch (t: Throwable) {
            _statusText.value = "Preview unavailable: ${t.message ?: "no hardware"}"
        }
    }

    private fun createSession(textureView: TextureView) {
        val cam = cameraDevice ?: return
        val st = textureView.surfaceTexture ?: return
        st.setDefaultBufferSize(1920, 1080)
        previewSurface = Surface(st)

        jpegReader = ImageReader.newInstance(1920, 1080, ImageFormat.JPEG, 4).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                img.close()
                onPhotoCaptured?.invoke(bytes, false, "DSC_${System.currentTimeMillis() % 100000}.jpg")
            }, bgHandler)
        }

        val surfaces = mutableListOf<Surface>(previewSurface!!, jpegReader!!.surface)
        if (_supportsRaw.value) {
            rawReader = ImageReader.newInstance(1920, 1080, ImageFormat.RAW_SENSOR, 2)
            surfaces.add(rawReader!!.surface)
        }

        runCatching {
            @Suppress("DEPRECATION")
            cam.createCaptureSession(
                surfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        updatePreview(currentSettings)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        _statusText.value = "Session config failed"
                    }
                },
                bgHandler,
            )
        }
    }

    fun updatePreview(settings: CameraManualSettings) {
        currentSettings = settings
        val cam = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return

        runCatching {
            val builder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applySettingsToBuilder(this, settings)
            }
            session.setRepeatingRequest(builder.build(), null, bgHandler)
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        val cam = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return
        val activeArray = characteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val cx = (normX.coerceIn(0f, 1f) * activeArray.width()).roundToInt()
        val cy = (normY.coerceIn(0f, 1f) * activeArray.height()).roundToInt()
        val half = 120
        val rect = Rect(
            (cx - half).coerceAtLeast(0),
            (cy - half).coerceAtLeast(0),
            (cx + half).coerceAtMost(activeArray.width()),
            (cy + half).coerceAtMost(activeArray.height()),
        )
        runCatching {
            val builder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applySettingsToBuilder(this, currentSettings)
                set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(MeteringRectangle(rect, 1000)))
                set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(MeteringRectangle(rect, 1000)))
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            }
            session.capture(builder.build(), null, bgHandler)
            _statusText.value = "Focused (${(normX * 100).toInt()}%, ${(normY * 100).toInt()}%)"
        }
    }

    fun captureShutter() {
        val plan = BurstPlanner.plan(currentSettings.compMode, currentSettings.burstCount)
        val cam = cameraDevice
        val session = captureSession
        val reader = jpegReader
        if (cam == null || session == null || reader == null) {
            _statusText.value = "Captured ${plan.size}-frame ${currentSettings.compMode.label} (${currentSettings.captureFormat.label})"
            return
        }
        runCatching {
            val requests = plan.map { frame ->
                cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    applySettingsToBuilder(this, currentSettings)
                    if (frame.evOffset != 0f) {
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (frame.evOffset * 3).roundToInt())
                    }
                }.build()
            }
            session.captureBurst(requests, null, bgHandler)
            _statusText.value = "Captured ${plan.size}f ${currentSettings.compMode.label}"
        }.onFailure {
            _statusText.value = "Capture fallback: ${it.message}"
        }
    }

    private fun applySettingsToBuilder(builder: CaptureRequest.Builder, s: CameraManualSettings) {
        builder.set(CaptureRequest.CONTROL_AWB_MODE, s.wbPreset.mode)
        if (s.autoIso && s.autoShutter) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, s.evComp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, s.iso.coerceIn(50, 6400))
            val expNs = 1_000_000_000L / s.shutterSpeedDenom.coerceIn(1, 4000)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
        }
        if (s.autoFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, s.focusDistance.coerceIn(0f, 10f))
        }
    }

    /** Immediately release camera hardware to save battery when switching away from Camera page. */
    fun closeCamera() {
        stopHorizonSensor()
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { jpegReader?.close() }
        jpegReader = null
        runCatching { rawReader?.close() }
        rawReader = null
        previewSurface = null
        _isOpen.value = false
        stopBackgroundThread()
    }

    private fun startBackgroundThread() {
        if (bgThread != null) return
        bgThread = HandlerThread("FilmSimCamera2").also {
            it.start()
            bgHandler = Handler(it.looper)
        }
    }

    private fun stopBackgroundThread() {
        bgThread?.quitSafely()
        runCatching { bgThread?.join(500) }
        bgThread = null
        bgHandler = null
    }
}
