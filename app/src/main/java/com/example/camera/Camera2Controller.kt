package com.example.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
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
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Display
import android.view.Surface
import android.view.TextureView
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.concurrent.Executor
import kotlin.math.abs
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
    val evComp: Int = 0, // exposure compensation steps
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
    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(CameraManager::class.java)
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)

    private val cameraLock = Any()

    @Volatile
    private var cameraDevice: CameraDevice? = null

    @Volatile
    private var captureSession: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var characteristics: CameraCharacteristics? = null
    private var previewSurface: Surface? = null
    private var opening = false

    private val pendingRawImages = ArrayDeque<Image>()
    private val pendingRawResults = ArrayDeque<TotalCaptureResult>()

    private val _isOpen = MutableStateFlow(false)
    val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    private val _statusText = MutableStateFlow("Camera standby")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _horizonAngleDeg = MutableStateFlow(0f)
    val horizonAngleDeg: StateFlow<Float> = _horizonAngleDeg.asStateFlow()

    private val _supportsRaw = MutableStateFlow(false)
    val supportsRaw: StateFlow<Boolean> = _supportsRaw.asStateFlow()

    @Volatile
    private var currentSettings = CameraManualSettings()
    var onPhotoCaptured: ((Uri, Boolean, String) -> Unit)? = null

    fun startHorizonSensor() {
        runCatching {
            val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            accel?.let {
                sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    fun stopHorizonSensor() {
        runCatching { sensorManager?.unregisterListener(this) }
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
        if (angle.isFinite()) {
            _horizonAngleDeg.value = angle.coerceIn(-45f, 45f)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @SuppressLint("MissingPermission")
    fun openCamera(textureView: TextureView, settings: CameraManualSettings) {
        currentSettings = settings
        val manager = cameraManager ?: run {
            _statusText.value = "Camera service unavailable"
            return
        }
        val handler: Handler
        synchronized(cameraLock) {
            if (cameraDevice != null || opening) return
            opening = true
            handler = startBackgroundThreadLocked()
        }
        startHorizonSensor()

        try {
            val camIds = manager.cameraIdList
            val camId = camIds.firstOrNull { id ->
                runCatching {
                    manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                }.getOrDefault(false)
            } ?: camIds.firstOrNull() ?: run {
                synchronized(cameraLock) { opening = false }
                _statusText.value = "No camera sensor available"
                return
            }

            val chars = manager.getCameraCharacteristics(camId)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSizes = streamMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
            val hasRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) &&
                !rawSizes.isNullOrEmpty()

            synchronized(cameraLock) {
                characteristics = chars
            }
            _supportsRaw.value = hasRaw

            manager.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        val shouldClose = synchronized(cameraLock) {
                            opening = false
                            if (bgHandler == null) {
                                true
                            } else {
                                cameraDevice = camera
                                false
                            }
                        }
                        if (shouldClose) {
                            runCatching { camera.close() }
                            return
                        }
                        _isOpen.value = true
                        _statusText.value = if (_supportsRaw.value) "Camera2 RAW Ready" else "Camera2 Ready"
                        createSession(textureView)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        runCatching { camera.close() }
                        synchronized(cameraLock) { opening = false }
                        _statusText.value = "Camera disconnected"
                        closeCamera()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        runCatching { camera.close() }
                        synchronized(cameraLock) { opening = false }
                        _statusText.value = "Camera error ($error)"
                        closeCamera()
                    }
                },
                handler,
            )
        } catch (t: SecurityException) {
            synchronized(cameraLock) { opening = false }
            _statusText.value = "Camera permission required"
        } catch (t: Throwable) {
            synchronized(cameraLock) { opening = false }
            _statusText.value = "Preview unavailable: ${t.message ?: "no hardware"}"
        }
    }

    private fun createSession(textureView: TextureView) {
        val cam: CameraDevice
        val chars: CameraCharacteristics
        val handler: Handler
        synchronized(cameraLock) {
            cam = cameraDevice ?: return
            chars = characteristics ?: return
            handler = bgHandler ?: return
        }

        val st = textureView.surfaceTexture ?: return
        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return

        val previewSize = chooseBestSize(
            choices = streamMap.getOutputSizes(SurfaceTexture::class.java),
            maxWidth = 1920,
            maxHeight = 1080,
            targetRatio = 4f / 3f,
        ) ?: Size(1280, 720)

        val jpegSize = chooseBestSize(
            choices = streamMap.getOutputSizes(ImageFormat.JPEG),
            maxWidth = 4096,
            maxHeight = 3072,
            targetRatio = previewSize.width.toFloat() / previewSize.height.coerceAtLeast(1),
        ) ?: previewSize

        val rawSize = if (_supportsRaw.value) {
            streamMap.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
        } else null

        runCatching { st.setDefaultBufferSize(previewSize.width, previewSize.height) }
        val pSurface = Surface(st)

        val jReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 4).apply {
            setOnImageAvailableListener({ reader ->
                val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val buf = img.planes.firstOrNull()?.buffer ?: return@setOnImageAvailableListener
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val fileName = "FS_${System.currentTimeMillis()}.jpg"
                    val res = SafeBitmapDecoder.saveToDcimFilmSim(
                        context = appContext,
                        displayName = fileName,
                        mimeType = "image/jpeg",
                    ) { out ->
                        out.write(bytes)
                        out.flush()
                        true
                    }
                    res.onSuccess { uri ->
                        _statusText.value = "Saved $fileName"
                        onPhotoCaptured?.invoke(uri, false, fileName)
                    }.onFailure { e ->
                        _statusText.value = "Save failed: ${e.message}"
                    }
                } finally {
                    runCatching { img.close() }
                }
            }, handler)
        }

        val rReader = if (rawSize != null) {
            ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    enqueueRawImage(img)
                }, handler)
            }
        } else null

        val surfaces = mutableListOf(pSurface, jReader.surface)
        if (rReader != null) surfaces.add(rReader.surface)

        synchronized(cameraLock) {
            previewSurface = pSurface
            jpegReader = jReader
            rawReader = rReader
        }

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                val valid = synchronized(cameraLock) {
                    if (cameraDevice == null) {
                        false
                    } else {
                        captureSession = session
                        true
                    }
                }
                if (!valid) {
                    runCatching { session.close() }
                    return
                }
                updatePreview(currentSettings)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                _statusText.value = "Session config failed"
            }
        }

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val outputs = surfaces.map { OutputConfiguration(it) }
                val executor = Executor { cmd -> handler.post(cmd) }
                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    executor,
                    sessionCallback,
                )
                cam.createCaptureSession(config)
            } else {
                @Suppress("DEPRECATION")
                cam.createCaptureSession(surfaces, sessionCallback, handler)
            }
        }.onFailure {
            _statusText.value = "Session error: ${it.message}"
        }
    }

    private fun enqueueRawImage(img: Image) {
        val result: TotalCaptureResult?
        val chars: CameraCharacteristics?
        synchronized(cameraLock) {
            chars = characteristics
            if (pendingRawResults.isNotEmpty()) {
                result = pendingRawResults.removeFirst()
            } else {
                // Keep queue bounded so ImageReader never stalls
                while (pendingRawImages.size >= 2) {
                    runCatching { pendingRawImages.removeFirst().close() }
                }
                pendingRawImages.addLast(img)
                return
            }
        }
        writeDngIfPossible(img, result, chars)
    }

    private fun enqueueRawResult(result: TotalCaptureResult) {
        val (img, chars) = synchronized(cameraLock) {
            if (pendingRawImages.isNotEmpty()) {
                pendingRawImages.removeFirst() to characteristics
            } else {
                while (pendingRawResults.size >= 4) {
                    pendingRawResults.removeFirst()
                }
                pendingRawResults.addLast(result)
                return
            }
        }
        writeDngIfPossible(img, result, chars)
    }

    private fun writeDngIfPossible(
        img: Image,
        result: TotalCaptureResult?,
        chars: CameraCharacteristics?,
    ) {
        try {
            if (result == null || chars == null) return
            val fileName = "FS_${System.currentTimeMillis()}.dng"
            val saveRes = SafeBitmapDecoder.saveToDcimFilmSim(
                context = appContext,
                displayName = fileName,
                mimeType = "image/x-adobe-dng",
            ) { out ->
                DngCreator(chars, result).use { creator ->
                    creator.writeImage(out, img)
                }
                true
            }
            saveRes.onSuccess { uri ->
                _statusText.value = "Saved RAW $fileName"
                onPhotoCaptured?.invoke(uri, true, fileName)
            }.onFailure { e ->
                _statusText.value = "DNG save failed: ${e.message}"
            }
        } catch (t: Throwable) {
            _statusText.value = "DNG write skipped: ${t.message}"
        } finally {
            runCatching { img.close() }
        }
    }

    fun updatePreview(settings: CameraManualSettings) {
        currentSettings = settings
        val cam: CameraDevice
        val session: CameraCaptureSession
        val surface: Surface
        val handler: Handler?
        synchronized(cameraLock) {
            cam = cameraDevice ?: return
            session = captureSession ?: return
            surface = previewSurface ?: return
            handler = bgHandler
        }

        runCatching {
            val builder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applySettingsToBuilder(this, settings)
            }
            session.setRepeatingRequest(builder.build(), null, handler)
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        val cam: CameraDevice
        val session: CameraCaptureSession
        val surface: Surface
        val chars: CameraCharacteristics
        val handler: Handler?
        synchronized(cameraLock) {
            cam = cameraDevice ?: return
            session = captureSession ?: return
            surface = previewSurface ?: return
            chars = characteristics ?: return
            handler = bgHandler
        }
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        if (activeArray.width() <= 0 || activeArray.height() <= 0) return

        val cx = (normX.coerceIn(0f, 1f) * activeArray.width()).roundToInt()
        val cy = (normY.coerceIn(0f, 1f) * activeArray.height()).roundToInt()
        val half = (minOf(activeArray.width(), activeArray.height()) / 10).coerceAtLeast(32)
        val rect = Rect(
            (cx - half).coerceIn(0, activeArray.width() - 1),
            (cy - half).coerceIn(0, activeArray.height() - 1),
            (cx + half).coerceIn(1, activeArray.width()),
            (cy + half).coerceIn(1, activeArray.height()),
        )
        if (rect.width() <= 0 || rect.height() <= 0) return

        runCatching {
            val builder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applySettingsToBuilder(this, currentSettings)
                val maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                if (maxAfRegions > 0) {
                    set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(MeteringRectangle(rect, 1000)))
                    set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                }
                if (maxAeRegions > 0) {
                    set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(MeteringRectangle(rect, 1000)))
                }
            }
            session.capture(builder.build(), null, handler)
            _statusText.value = "Focused (${(normX * 100).toInt()}%, ${(normY * 100).toInt()}%)"
        }
    }

    fun captureShutter() {
        val settings = currentSettings
        val plan = BurstPlanner.plan(settings.compMode, settings.burstCount)
        val cam: CameraDevice?
        val session: CameraCaptureSession?
        val jReader: ImageReader?
        val rReader: ImageReader?
        val chars: CameraCharacteristics?
        val handler: Handler?
        synchronized(cameraLock) {
            cam = cameraDevice
            session = captureSession
            jReader = jpegReader
            rReader = rawReader
            chars = characteristics
            handler = bgHandler
        }

        if (cam == null || session == null || jReader == null) {
            _statusText.value = "Camera standby — grant permission & wait for preview"
            return
        }

        val wantRaw = rReader != null &&
            (settings.captureFormat == CaptureFormat.RAW || settings.captureFormat == CaptureFormat.RAW_JPEG)
        val wantJpeg = settings.captureFormat == CaptureFormat.JPEG ||
            settings.captureFormat == CaptureFormat.RAW_JPEG || !wantRaw

        val aeRange = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)

        runCatching {
            val requests = plan.map { frame ->
                cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    if (wantJpeg) addTarget(jReader.surface)
                    if (wantRaw && rReader != null) addTarget(rReader.surface)
                    applySettingsToBuilder(this, settings)
                    if (frame.evOffset != 0f && settings.autoIso && settings.autoShutter && aeRange != null) {
                        val step = (settings.evComp + (frame.evOffset * 3).roundToInt())
                            .coerceIn(aeRange.lower, aeRange.upper)
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, step)
                    }
                }.build()
            }

            val callback = if (wantRaw) {
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        enqueueRawResult(result)
                    }
                }
            } else null

            if (requests.size == 1) {
                session.capture(requests.first(), callback, handler)
            } else {
                session.captureBurst(requests, callback, handler)
            }
            _statusText.value = "Capturing ${plan.size}f ${settings.compMode.label}…"
        }.onFailure {
            _statusText.value = "Capture error: ${it.message}"
        }
    }

    private fun applySettingsToBuilder(builder: CaptureRequest.Builder, s: CameraManualSettings) {
        val chars = synchronized(cameraLock) { characteristics }

        // 1. White balance — only apply modes advertised by device
        val supportedAwb = chars?.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
        val wbMode = if (supportedAwb == null || supportedAwb.contains(s.wbPreset.mode)) {
            s.wbPreset.mode
        } else {
            CaptureRequest.CONTROL_AWB_MODE_AUTO
        }
        builder.set(CaptureRequest.CONTROL_AWB_MODE, wbMode)

        // 2. Exposure / ISO / Shutter clamped strictly to hardware ranges
        val isoRange = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val aeRange = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val canManualSensor = chars?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true

        if ((s.autoIso && s.autoShutter) || !canManualSensor) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            if (aeRange != null) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    s.evComp.coerceIn(aeRange.lower, aeRange.upper),
                )
            }
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val safeIso = if (isoRange != null) s.iso.coerceIn(isoRange.lower, isoRange.upper) else s.iso.coerceIn(50, 6400)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, safeIso)
            val requestedExpNs = 1_000_000_000L / s.shutterSpeedDenom.coerceIn(1, 4000)
            val safeExpNs = if (expRange != null) {
                requestedExpNs.coerceIn(expRange.lower, expRange.upper)
            } else requestedExpNs
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, safeExpNs)
        }

        // 3. Focus clamped strictly to LENS_INFO_MINIMUM_FOCUS_DISTANCE
        val supportedAf = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val minFocusDist = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (s.autoFocus || minFocusDist <= 0f) {
            val preferredAf = when {
                supportedAf?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                supportedAf?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true ->
                    CaptureRequest.CONTROL_AF_MODE_AUTO
                else -> CaptureRequest.CONTROL_AF_MODE_OFF
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, preferredAf)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, s.focusDistance.coerceIn(0f, minFocusDist))
        }

        // 4. Zoom (CONTROL_ZOOM_RATIO on API 30+, SCALER_CROP_REGION on API 26-29)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zRange = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zRange != null) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, s.zoomRatio.coerceIn(zRange.lower, zRange.upper))
            }
        } else {
            val active = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val maxZoom = (chars?.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceAtLeast(1f)
            if (active != null && active.width() > 0 && active.height() > 0) {
                val z = s.zoomRatio.coerceIn(1f, maxZoom)
                val cropW = (active.width() / z).roundToInt().coerceAtLeast(2)
                val cropH = (active.height() / z).roundToInt().coerceAtLeast(2)
                val dx = (active.width() - cropW) / 2
                val dy = (active.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(dx, dy, dx + cropW, dy + cropH))
            }
        }
    }

    /** Immediately release camera hardware to save battery when switching away from Camera page. */
    fun closeCamera() {
        stopHorizonSensor()
        val oldSession: CameraCaptureSession?
        val oldCamera: CameraDevice?
        val oldJpeg: ImageReader?
        val oldRaw: ImageReader?
        val oldSurface: Surface?
        val oldThread: HandlerThread?
        val imgsToClose: List<Image>

        synchronized(cameraLock) {
            opening = false
            oldSession = captureSession
            captureSession = null
            oldCamera = cameraDevice
            cameraDevice = null
            oldJpeg = jpegReader
            jpegReader = null
            oldRaw = rawReader
            rawReader = null
            oldSurface = previewSurface
            previewSurface = null
            oldThread = bgThread
            bgThread = null
            bgHandler = null
            imgsToClose = pendingRawImages.toList()
            pendingRawImages.clear()
            pendingRawResults.clear()
        }

        imgsToClose.forEach { runCatching { it.close() } }
        runCatching { oldSession?.stopRepeating() }
        runCatching { oldSession?.abortCaptures() }
        runCatching { oldSession?.close() }
        runCatching { oldCamera?.close() }
        runCatching { oldJpeg?.close() }
        runCatching { oldRaw?.close() }
        runCatching { oldSurface?.release() }
        _isOpen.value = false

        if (oldThread != null) {
            oldThread.quitSafely()
            // Never join() the background thread from inside itself (e.g., onDisconnected/onError callbacks)
            if (Thread.currentThread() !== oldThread) {
                runCatching { oldThread.join(400) }
            }
        }
    }

    private fun startBackgroundThreadLocked(): Handler {
        val existing = bgHandler
        if (bgThread != null && existing != null) return existing
        val thread = HandlerThread("FilmSimCamera2").also { it.start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler
        return handler
    }

    private fun chooseBestSize(
        choices: Array<Size>?,
        maxWidth: Int,
        maxHeight: Int,
        targetRatio: Float,
    ): Size? {
        if (choices.isNullOrEmpty()) return null
        val bounded = choices.filter { it.width <= maxWidth && it.height <= maxHeight }
        val pool = if (bounded.isNotEmpty()) bounded else choices.toList()
        return pool.minByOrNull { s ->
            val ratio = s.width.toFloat() / s.height.coerceAtLeast(1)
            val ratioPenalty = abs(ratio - targetRatio) * 10_000f
            val areaScore = -(s.width.toLong() * s.height.toLong()).toFloat() / 1_000_000f
            ratioPenalty + areaScore
        }
    }
}
