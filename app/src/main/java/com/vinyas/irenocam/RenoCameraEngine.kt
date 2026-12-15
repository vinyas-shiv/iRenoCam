package com.vinyas.irenocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ThermalTier(val badge: String) {
    COOL("Cool · Auto AE"),
    WARM_ECO("Warm · Eco"),
    THERMAL_GUARD("Thermal Guard")
}

data class ThermalSnapshot(
    val tempCelsius: Float = 33.0f,
    val tier: ThermalTier = ThermalTier.COOL
)

class ThermalGuardian(private val context: Context) {

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var batteryTempC: Float = 33.0f
    private var osThermalStatus: Int = 0
    private var started: Boolean = false

    private val _state = MutableStateFlow(ThermalSnapshot())
    val state: StateFlow<ThermalSnapshot> = _state.asStateFlow()

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 330) ?: 330
            batteryTempC = tenths / 10f
            recompute()
        }
    }

    private var thermalListenerObj: Any? = null

    fun start() {
        if (started) return
        started = true
        runCatching {
            val sticky = context.registerReceiver(
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            val tenths = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 330) ?: 330
            batteryTempC = tenths / 10f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            registerQThermalListener()
        }
        recompute()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { context.unregisterReceiver(batteryReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            unregisterQThermalListener()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun registerQThermalListener() {
        osThermalStatus = powerManager.currentThermalStatus
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            osThermalStatus = status
            recompute()
        }
        thermalListenerObj = listener
        runCatching {
            powerManager.addThermalStatusListener(ContextCompat.getMainExecutor(context), listener)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun unregisterQThermalListener() {
        val listener = thermalListenerObj as? PowerManager.OnThermalStatusChangedListener ?: return
        runCatching { powerManager.removeThermalStatusListener(listener) }
        thermalListenerObj = null
    }

    private fun recompute() {
        val tier = when {
            osThermalStatus >= 3 || batteryTempC >= 42.5f -> ThermalTier.THERMAL_GUARD
            osThermalStatus >= 1 || batteryTempC >= 39.2f -> ThermalTier.WARM_ECO
            else -> ThermalTier.COOL
        }
        _state.value = ThermalSnapshot(tempCelsius = batteryTempC, tier = tier)
    }
}

enum class RenoLensStop(
    val label: String,
    val targetZoom: Float,
    val hardwareSpec: String
) {
    ULTRAWIDE("0.6", 0.6f, "16mm · IMX355"),
    MAIN_1X("1x", 1.0f, "24mm · IMX890 OIS"),
    PORTRAIT_2X("2x", 2.0f, "48mm · Optical Crop"),
    PERISCOPE_3X("3x", 3.0f, "71mm · OV64B Periscope"),
    PERISCOPE_6X("6x", 6.0f, "142mm · Periscope Tele")
}

enum class FlashSetting(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On"),
    TORCH("Torch")
}

data class DiscoveredSensorInfo(
    val cameraId: String,
    val isFront: Boolean,
    val isInCameraIdList: Boolean,
    val isPhysicalSubOfMain: Boolean,
    val isLogicalMultiCamera: Boolean,
    val focalMm: Float,
    val eq35mm: Float,
    val aperture: Float,
    val maxJpegWidth: Int,
    val maxJpegHeight: Int,
    val roleTag: String
) {
    val shortSummary: String
        get() = "ID $cameraId · $roleTag (${String.format(Locale.US, "%.1fmm f/%.1f %dx%d", focalMm, aperture, maxJpegWidth, maxJpegHeight)})"
}

data class CameraUiState(
    val isReady: Boolean = false,
    val isFrontCamera: Boolean = false,
    val activeLens: RenoLensStop = RenoLensStop.MAIN_1X,
    val currentZoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 0.6f,
    val maxZoomRatio: Float = 20.0f,
    val hasUltrawide: Boolean = true,
    val flashSetting: FlashSetting = FlashSetting.OFF,
    val timerSeconds: Int = 0,
    val showGrid: Boolean = true,
    val aspect: CaptureAspect = CaptureAspect.RATIO_4_3,
    val isAutoExposure: Boolean = true,
    val evStops: Float = 0.0f,
    val minEvStops: Float = -2.0f,
    val maxEvStops: Float = 2.0f,
    val isCapturing: Boolean = false,
    val countdownRemaining: Int = 0,
    val lastPhotoUri: Uri? = null,
    val lastThumbnail: Bitmap? = null,
    val statusNote: String = "24mm · IMX890 OIS",
    val discoveredSensors: List<DiscoveredSensorInfo> = emptyList(),
    val manualSensorOverrideId: String? = null
)

private enum class OpenStrategy {
    DIRECT_CAMERA_ID,
    LOGICAL_WITH_PHYSICAL_SUB_ID,
    LOGICAL_ZOOM_RATIO
}

private data class Camera2Route(
    val strategy: OpenStrategy,
    val parentCameraIdToOpen: String,
    val physicalSubId: String?,
    val effectiveSensorIdForSpecs: String,
    val sensorZoomFactor: Float,
    val badge: String
)

class RenoCameraController(
    private val appContext: Context,
    val thermalGuardian: ThermalGuardian
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val openCloseLock = Semaphore(1)

    private val cameraThread = HandlerThread("iRenoCam-Camera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val cameraExecutor = Executor { command -> cameraHandler.post(command) }

    private val saveExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "iRenoCam-GPU-Save").apply { priority = Thread.NORM_PRIORITY }
    }

    private var surfaceTexture: SurfaceTexture? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    private var activeOpenChars: CameraCharacteristics? = null
    private var activeSensorChars: CameraCharacteristics? = null
    private var activeRoute: Camera2Route? = null

    private var mainRearId: String = "0"
    private var frontSelfieId: String = "1"
    private var ultrawideSensorId: String? = null
    private var periscopeTeleSensorId: String? = null
    private var logicalMinZoom: Float = 1.0f
    private var logicalMaxZoom: Float = 20.0f
    private val physicalIdsUnderMain = mutableSetOf<String>()

    private val directOpenBlockedIds = mutableSetOf<String>()
    private val physicalStreamBlockedIds = mutableSetOf<String>()
    private var sensorsDiscovered = false

    private var activeAfRegions: Array<MeteringRectangle>? = null
    private var activeAeRegions: Array<MeteringRectangle>? = null
    private val clearFocusRunnable = Runnable {
        activeAfRegions = null
        activeAeRegions = null
        updateRepeatingPreview()
    }

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    init {
        saveExecutor.execute {
            val latest = IphoneColorEngine.loadLatestSavedPhoto(appContext)
            if (latest != null) {
                mainHandler.post {
                    if (_uiState.value.lastPhotoUri == null) {
                        _uiState.value = _uiState.value.copy(
                            lastPhotoUri = latest.first,
                            lastThumbnail = latest.second
                        )
                    }
                }
            }
        }
    }

    fun onViewfinderSurfaceAvailable(st: SurfaceTexture) {
        surfaceTexture = st
        cameraHandler.post {
            if (!sensorsDiscovered) {
                discoverAllRenoSensors()
            }
            reopenCameraOnHandler()
        }
    }

    fun resumeIfSurfaceReady() {
        if (surfaceTexture != null) {
            cameraHandler.post {
                if (!sensorsDiscovered) {
                    discoverAllRenoSensors()
                }
                if (cameraDevice == null) {
                    reopenCameraOnHandler()
                }
            }
        }
    }

    private fun discoverAllRenoSensors() {
        val listedIds = runCatching { cameraManager.cameraIdList.toSet() }.getOrDefault(emptySet())
        val candidateIds = linkedSetOf<String>()
        candidateIds.addAll(listedIds)
        for (i in 0..15) {
            candidateIds.add(i.toString())
        }

        val charsById = linkedMapOf<String, CameraCharacteristics>()
        for (id in candidateIds) {
            val ch = runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull()
            if (ch != null) {
                charsById[id] = ch
            }
        }

        physicalIdsUnderMain.clear()
        charsById["0"]?.let { mainCh ->
            val pIds = runCatching { mainCh.physicalCameraIds }.getOrDefault(emptySet())
            for (pid in pIds) {
                physicalIdsUnderMain.add(pid)
                if (!charsById.containsKey(pid)) {
                    runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull()?.let {
                        charsById[pid] = it
                    }
                }
            }
        }

        mainRearId = charsById.entries.firstOrNull {
            it.key == "0" && it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }?.key ?: charsById.entries.firstOrNull {
            it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }?.key ?: "0"

        frontSelfieId = charsById.entries.firstOrNull {
            it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        }?.key ?: "1"

        charsById[mainRearId]?.let { mainCh ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                mainCh.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { zr ->
                    logicalMinZoom = zr.lower
                    logicalMaxZoom = zr.upper
                }
            }
        }

        val mainFocal = charsById[mainRearId]
            ?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull() ?: 5.5f

        val discovered = mutableListOf<DiscoveredSensorInfo>()
        var bestTeleId: String? = null
        var bestTeleScore = -1
        var bestUwId: String? = null
        var bestUwScore = -1

        for ((id, ch) in charsById) {
            val facing = ch.get(CameraCharacteristics.LENS_FACING) ?: continue
            val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT
            val focals = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val focal = if (focals != null && focals.isNotEmpty()) focals[0] else 0f
            val apertures = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            val aperture = if (apertures != null && apertures.isNotEmpty()) apertures[0] else 0f
            val physSize = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val eq35 = if (physSize != null && physSize.width > 0.5f && focal > 0f) {
                (focal * 36f) / physSize.width
            } else {
                focal * 4.8f
            }

            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            val isLogical = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)

            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            val allSizes = if (jpegSizes.isNotEmpty()) jpegSizes else yuvSizes
            val largest = allSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
            val maxW = largest?.width ?: 0
            val maxH = largest?.height ?: 0
            val pixelArr = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val arrW = pixelArr?.width ?: maxW

            var role = when {
                isFront -> "Front Selfie"
                id == mainRearId -> if (isLogical) "Logical Rear Main" else "Rear 1x Main"
                else -> "Rear Aux"
            }

            if (!isFront && id != mainRearId && allSizes.isNotEmpty()) {
                var teleScore = 0
                if (focal >= 8.0f || eq35 >= 44f || (focal > mainFocal * 1.45f && mainFocal > 0f)) teleScore += 100
                if (maxW in 4500..4750 || arrW in 4500..4750 || arrW >= 9000) teleScore += 85
                if (aperture in 2.42f..2.68f) teleScore += 70
                if (!isLogical) teleScore += 15
                if (id == "3" || id == "4") teleScore += 10

                var uwScore = 0
                if (focal in 0.8f..3.6f || (eq35 in 10f..21f) || (focal > 0f && focal < mainFocal * 0.75f)) uwScore += 100
                if (maxW in 3200..3360 || arrW in 3200..3360) uwScore += 65
                if (aperture in 2.15f..2.30f) uwScore += 30
                if (!isLogical) uwScore += 15

                if (teleScore >= 65 && teleScore > uwScore) {
                    role = "3x OV64B Periscope"
                    if (teleScore > bestTeleScore) {
                        bestTeleScore = teleScore
                        bestTeleId = id
                    }
                } else if (uwScore >= 65) {
                    role = "0.6x IMX355 Ultrawide"
                    if (uwScore > bestUwScore) {
                        bestUwScore = uwScore
                        bestUwId = id
                    }
                }
            }

            discovered.add(
                DiscoveredSensorInfo(
                    cameraId = id,
                    isFront = isFront,
                    isInCameraIdList = listedIds.contains(id),
                    isPhysicalSubOfMain = physicalIdsUnderMain.contains(id),
                    isLogicalMultiCamera = isLogical,
                    focalMm = focal,
                    eq35mm = eq35,
                    aperture = aperture,
                    maxJpegWidth = maxW,
                    maxJpegHeight = maxH,
                    roleTag = role
                )
            )
        }

        periscopeTeleSensorId = bestTeleId
        ultrawideSensorId = bestUwId
        sensorsDiscovered = true

        val hasUw = logicalMinZoom <= 0.85f || bestUwId != null
        mainHandler.post {
            _uiState.value = _uiState.value.copy(
                hasUltrawide = hasUw,
                minZoomRatio = if (hasUw) 0.6f else 1.0f,
                maxZoomRatio = logicalMaxZoom.coerceAtLeast(15f),
                discoveredSensors = discovered
            )
        }
    }

    private fun computeRoute(state: CameraUiState): Camera2Route {
        state.manualSensorOverrideId?.let { forcedId ->
            if (!directOpenBlockedIds.contains(forcedId)) {
                return Camera2Route(
                    strategy = OpenStrategy.DIRECT_CAMERA_ID,
                    parentCameraIdToOpen = forcedId,
                    physicalSubId = null,
                    effectiveSensorIdForSpecs = forcedId,
                    sensorZoomFactor = 1.0f,
                    badge = "Direct ID #$forcedId"
                )
            } else if (physicalIdsUnderMain.contains(forcedId) && !physicalStreamBlockedIds.contains(forcedId)) {
                return Camera2Route(
                    strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
                    parentCameraIdToOpen = mainRearId,
                    physicalSubId = forcedId,
                    effectiveSensorIdForSpecs = forcedId,
                    sensorZoomFactor = 1.0f,
                    badge = "Phys ID #$forcedId"
                )
            }
        }

        if (state.isFrontCamera) {
            return Camera2Route(
                strategy = OpenStrategy.DIRECT_CAMERA_ID,
                parentCameraIdToOpen = frontSelfieId,
                physicalSubId = null,
                effectiveSensorIdForSpecs = frontSelfieId,
                sensorZoomFactor = 1.0f,
                badge = "IMX709 Front"
            )
        }

        return when (state.activeLens) {
            RenoLensStop.ULTRAWIDE -> {
                val uwId = ultrawideSensorId
                when {
                    uwId != null && !directOpenBlockedIds.contains(uwId) -> Camera2Route(
                        strategy = OpenStrategy.DIRECT_CAMERA_ID,
                        parentCameraIdToOpen = uwId,
                        physicalSubId = null,
                        effectiveSensorIdForSpecs = uwId,
                        sensorZoomFactor = 1.0f,
                        badge = "IMX355 ID #$uwId"
                    )
                    uwId != null && physicalIdsUnderMain.contains(uwId) && !physicalStreamBlockedIds.contains(uwId) -> Camera2Route(
                        strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
                        parentCameraIdToOpen = mainRearId,
                        physicalSubId = uwId,
                        effectiveSensorIdForSpecs = uwId,
                        sensorZoomFactor = 1.0f,
                        badge = "IMX355 Phys #$uwId"
                    )
                    else -> Camera2Route(
                        strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
                        parentCameraIdToOpen = mainRearId,
                        physicalSubId = null,
                        effectiveSensorIdForSpecs = mainRearId,
                        sensorZoomFactor = logicalMinZoom.coerceAtMost(1.0f),
                        badge = "Logical ${String.format(Locale.US, "%.1fx", logicalMinZoom)}"
                    )
                }
            }

            RenoLensStop.MAIN_1X -> Camera2Route(
                strategy = OpenStrategy.DIRECT_CAMERA_ID,
                parentCameraIdToOpen = mainRearId,
                physicalSubId = null,
                effectiveSensorIdForSpecs = mainRearId,
                sensorZoomFactor = 1.0f,
                badge = "IMX890 ID #$mainRearId"
            )

            RenoLensStop.PORTRAIT_2X -> Camera2Route(
                strategy = OpenStrategy.DIRECT_CAMERA_ID,
                parentCameraIdToOpen = mainRearId,
                physicalSubId = null,
                effectiveSensorIdForSpecs = mainRearId,
                sensorZoomFactor = 2.0f,
                badge = "IMX890 2x"
            )

            RenoLensStop.PERISCOPE_3X, RenoLensStop.PERISCOPE_6X -> {
                val teleId = periscopeTeleSensorId
                val periscopeCrop = if (state.activeLens == RenoLensStop.PERISCOPE_6X) 2.0f else 1.0f
                val logicalFallbackZoom = if (state.activeLens == RenoLensStop.PERISCOPE_6X) 6.0f else 3.0f
                when {
                    teleId != null && !directOpenBlockedIds.contains(teleId) -> Camera2Route(
                        strategy = OpenStrategy.DIRECT_CAMERA_ID,
                        parentCameraIdToOpen = teleId,
                        physicalSubId = null,
                        effectiveSensorIdForSpecs = teleId,
                        sensorZoomFactor = periscopeCrop,
                        badge = "OV64B ID #$teleId"
                    )
                    teleId != null && !physicalStreamBlockedIds.contains(teleId) -> Camera2Route(
                        strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
                        parentCameraIdToOpen = mainRearId,
                        physicalSubId = teleId,
                        effectiveSensorIdForSpecs = teleId,
                        sensorZoomFactor = periscopeCrop,
                        badge = "OV64B Phys #$teleId"
                    )
                    else -> Camera2Route(
                        strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
                        parentCameraIdToOpen = mainRearId,
                        physicalSubId = null,
                        effectiveSensorIdForSpecs = mainRearId,
                        sensorZoomFactor = logicalFallbackZoom,
                        badge = "Logical ${logicalFallbackZoom.toInt()}x (No Aux ID)"
                    )
                }
            }
        }
    }

    @Suppress("MissingPermission")
    private fun reopenCameraOnHandler() {
        val st = surfaceTexture ?: return
        val state = _uiState.value
        val route = computeRoute(state)

        closeCurrentSessionOnHandler()

        val openChars = runCatching {
            cameraManager.getCameraCharacteristics(route.parentCameraIdToOpen)
        }.getOrNull()
        val specChars = runCatching {
            cameraManager.getCameraCharacteristics(route.effectiveSensorIdForSpecs)
        }.getOrNull() ?: openChars

        if (openChars == null || specChars == null) {
            handleRouteFailureAndFallback(route)
            return
        }

        activeOpenChars = openChars
        activeSensorChars = specChars
        activeRoute = route

        val is169 = state.aspect == CaptureAspect.RATIO_16_9
        val previewSize = chooseOptimalPreviewSize(specChars, openChars, is169)
        val jpegSize = chooseOptimalJpegSize(specChars, openChars, is169)

        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val pSurface = Surface(st)
        previewSurface = pSurface

        val reader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
        jpegReader = reader

        val expRange = specChars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val expStep = specChars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()
            ?.let { if (it <= 0f) 0.1667f else it } ?: 0.1667f
        val minEv = if (expRange != null) (expRange.lower * expStep).coerceAtLeast(-3f) else -2f
        val maxEv = if (expRange != null) (expRange.upper * expStep).coerceAtMost(3f) else 2f

        val labelSpec = when {
            state.manualSensorOverrideId != null -> "Sensor #${state.manualSensorOverrideId} (${jpegSize.width}x${jpegSize.height})"
            state.isFrontCamera -> "32MP · IMX709 Selfie"
            else -> "${state.activeLens.hardwareSpec} · ${route.badge}"
        }
        mainHandler.post {
            _uiState.value = _uiState.value.copy(
                minEvStops = minEv,
                maxEvStops = maxEv,
                statusNote = labelSpec
            )
        }

        try {
            if (!openCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)) return
            cameraManager.openCamera(
                route.parentCameraIdToOpen,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        openCloseLock.release()
                        cameraDevice = camera
                        createCaptureSessionOnHandler(camera, route, pSurface, reader.surface)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        openCloseLock.release()
                        runCatching { camera.close() }
                        if (cameraDevice === camera) cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        openCloseLock.release()
                        runCatching { camera.close() }
                        if (cameraDevice === camera) cameraDevice = null
                        handleRouteFailureAndFallback(route)
                    }
                },
                cameraHandler
            )
        } catch (_: Throwable) {
            if (openCloseLock.availablePermits() == 0) {
                openCloseLock.release()
            }
            handleRouteFailureAndFallback(route)
        }
    }

    private fun handleRouteFailureAndFallback(failedRoute: Camera2Route) {
        when (failedRoute.strategy) {
            OpenStrategy.DIRECT_CAMERA_ID -> {
                if (failedRoute.parentCameraIdToOpen != mainRearId &&
                    failedRoute.parentCameraIdToOpen != frontSelfieId
                ) {
                    directOpenBlockedIds.add(failedRoute.parentCameraIdToOpen)
                    if (_uiState.value.manualSensorOverrideId == failedRoute.parentCameraIdToOpen &&
                        !physicalIdsUnderMain.contains(failedRoute.parentCameraIdToOpen)
                    ) {
                        mainHandler.post {
                            _uiState.value = _uiState.value.copy(manualSensorOverrideId = null)
                        }
                    }
                    cameraHandler.post { reopenCameraOnHandler() }
                }
            }
            OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID -> {
                failedRoute.physicalSubId?.let { physicalStreamBlockedIds.add(it) }
                if (_uiState.value.manualSensorOverrideId == failedRoute.physicalSubId) {
                    mainHandler.post {
                        _uiState.value = _uiState.value.copy(manualSensorOverrideId = null)
                    }
                }
                cameraHandler.post { reopenCameraOnHandler() }
            }
            OpenStrategy.LOGICAL_ZOOM_RATIO -> Unit
        }
    }

    private fun createCaptureSessionOnHandler(
        camera: CameraDevice,
        route: Camera2Route,
        pSurface: Surface,
        jSurface: Surface
    ) {
        try {
            val outPreview = OutputConfiguration(pSurface)
            val outJpeg = OutputConfiguration(jSurface)
            if (route.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID && route.physicalSubId != null) {
                outPreview.setPhysicalCameraId(route.physicalSubId)
                outJpeg.setPhysicalCameraId(route.physicalSubId)
            }

            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(outPreview, outJpeg),
                cameraExecutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice !== camera) return
                        captureSession = session
                        val builder = runCatching {
                            camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(pSurface)
                            }
                        }.getOrNull() ?: return
                        previewRequestBuilder = builder
                        apply3AAndZoomToBuilder(builder, isStillCapture = false)
                        runCatching {
                            session.setRepeatingRequest(builder.build(), null, cameraHandler)
                        }
                        mainHandler.post {
                            _uiState.value = _uiState.value.copy(isReady = true)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        handleRouteFailureAndFallback(route)
                    }
                }
            )
            camera.createCaptureSession(sessionConfig)
        } catch (_: Throwable) {
            handleRouteFailureAndFallback(route)
        }
    }

    private fun apply3AAndZoomToBuilder(
        builder: CaptureRequest.Builder,
        isStillCapture: Boolean
    ) {
        val state = _uiState.value
        val chars = activeSensorChars ?: activeOpenChars ?: return
        val openChars = activeOpenChars ?: chars
        val route = activeRoute ?: return

        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

        val availAf = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        val desiredAf = if (activeAfRegions != null && availAf.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) {
            CameraMetadata.CONTROL_AF_MODE_AUTO
        } else if (availAf.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        } else if (availAf.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) {
            CameraMetadata.CONTROL_AF_MODE_AUTO
        } else {
            null
        }
        if (desiredAf != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, desiredAf)
        }

        val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        when {
            !hasFlash || state.flashSetting == FlashSetting.OFF -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            }
            state.flashSetting == FlashSetting.TORCH -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
            }
            state.flashSetting == FlashSetting.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            }
            state.flashSetting == FlashSetting.ON -> {
                if (isStillCapture) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_SINGLE)
                } else {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                }
            }
        }

        if (!isStillCapture) {
            val fpsRanges = openChars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val variableRange = fpsRanges
                ?.filter { it.upper == 30 && it.lower <= 15 }
                ?.minByOrNull { it.lower }
            if (variableRange != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, variableRange)
            }
        }

        val expRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val expStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.1667f
        if (expRange != null && expStep > 0f) {
            val idx = if (state.isAutoExposure) {
                0
            } else {
                (state.evStops / expStep).roundToInt().coerceIn(expRange.lower, expRange.upper)
            }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
        }

        val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        if (maxAf > 0 && activeAfRegions != null) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, activeAfRegions)
        }
        val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAe > 0 && activeAeRegions != null) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, activeAeRegions)
        }

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (oisModes != null && oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        }

        val zFactor = route.sensorZoomFactor.coerceAtLeast(0.5f)
        var appliedZoomRatio = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zRange = openChars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zRange != null && (zRange.upper > 1.05f || zRange.lower < 0.95f)) {
                builder.set(
                    CaptureRequest.CONTROL_ZOOM_RATIO,
                    zFactor.coerceIn(zRange.lower, zRange.upper)
                )
                appliedZoomRatio = true
            }
        }
        if (!appliedZoomRatio && zFactor > 1.01f) {
            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (activeArray != null && activeArray.width() > 64 && activeArray.height() > 64) {
                val maxDig = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 8f)
                    .coerceAtLeast(1f)
                val effZ = zFactor.coerceIn(1f, maxDig)
                val cropW = (activeArray.width() / effZ).toInt().coerceAtLeast(64)
                val cropH = (activeArray.height() / effZ).toInt().coerceAtLeast(64)
                val left = activeArray.left + (activeArray.width() - cropW) / 2
                val top = activeArray.top + (activeArray.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
            }
        }

        if (isStillCapture) {
            builder.set(CaptureRequest.JPEG_QUALITY, 96.toByte())
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            builder.set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
        }
    }

    private fun updateRepeatingPreview() {
        cameraHandler.post {
            val session = captureSession ?: return@post
            val builder = previewRequestBuilder ?: return@post
            apply3AAndZoomToBuilder(builder, isStillCapture = false)
            runCatching {
                session.setRepeatingRequest(builder.build(), null, cameraHandler)
            }
        }
    }

    private fun chooseOptimalPreviewSize(
        specChars: CameraCharacteristics,
        openChars: CameraCharacteristics,
        is169: Boolean
    ): Size {
        val targetRatio = if (is169) 16f / 9f else 4f / 3f
        val specSizes = specChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val openSizes = openChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()

        val shared = if (specChars !== openChars && openSizes.isNotEmpty()) {
            specSizes.filter { s -> openSizes.any { it.width == s.width && it.height == s.height } }
        } else {
            specSizes
        }
        val pool = shared.ifEmpty { specSizes.ifEmpty { openSizes } }
        if (pool.isEmpty()) return if (is169) Size(1920, 1080) else Size(1440, 1080)

        val matching = pool.filter { s ->
            val r = max(s.width, s.height).toFloat() / min(s.width, s.height).coerceAtLeast(1)
            abs(r - targetRatio) < 0.08f && max(s.width, s.height) <= 1920
        }
        return matching.maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: pool.filter { max(it.width, it.height) <= 1920 }
                .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: pool.first()
    }

    private fun chooseOptimalJpegSize(
        specChars: CameraCharacteristics,
        openChars: CameraCharacteristics,
        is169: Boolean
    ): Size {
        val targetRatio = if (is169) 16f / 9f else 4f / 3f
        val specSizes = specChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        val openSizes = openChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()

        val pool = specSizes.ifEmpty { openSizes }
        if (pool.isEmpty()) return Size(4096, 3072)

        val matchingBinned = pool.filter { s ->
            val r = max(s.width, s.height).toFloat() / min(s.width, s.height).coerceAtLeast(1)
            abs(r - targetRatio) < 0.08f && max(s.width, s.height) <= 4700
        }
        return matchingBinned.maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: pool.filter { max(it.width, it.height) <= 4700 }
                .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: pool.minByOrNull { it.width.toLong() * it.height.toLong() }!!
    }

    fun selectLens(stop: RenoLensStop) {
        val prev = _uiState.value
        if (prev.isFrontCamera) return

        cameraHandler.removeCallbacks(clearFocusRunnable)
        activeAfRegions = null
        activeAeRegions = null

        val nextState = prev.copy(
            activeLens = stop,
            currentZoomRatio = stop.targetZoom,
            isAutoExposure = true,
            evStops = 0.0f,
            manualSensorOverrideId = null
        )
        _uiState.value = nextState

        cameraHandler.post {
            val nextRoute = computeRoute(nextState)
            val curRoute = activeRoute
            val sameOpenSession = cameraDevice != null &&
                captureSession != null &&
                curRoute != null &&
                curRoute.strategy == nextRoute.strategy &&
                curRoute.parentCameraIdToOpen == nextRoute.parentCameraIdToOpen &&
                curRoute.physicalSubId == nextRoute.physicalSubId

            if (sameOpenSession) {
                activeRoute = nextRoute
                mainHandler.post {
                    _uiState.value = _uiState.value.copy(
                        statusNote = "${stop.hardwareSpec} · ${nextRoute.badge}"
                    )
                }
                updateRepeatingPreview()
            } else {
                reopenCameraOnHandler()
            }
        }
    }

    fun selectHardwareSensorDirectly(sensor: DiscoveredSensorInfo?) {
        cameraHandler.removeCallbacks(clearFocusRunnable)
        activeAfRegions = null
        activeAeRegions = null

        if (sensor == null) {
            _uiState.value = _uiState.value.copy(
                manualSensorOverrideId = null,
                isAutoExposure = true,
                evStops = 0.0f
            )
        } else {
            val matchingStop = when {
                sensor.roleTag.contains("Periscope") -> RenoLensStop.PERISCOPE_3X
                sensor.roleTag.contains("Ultrawide") -> RenoLensStop.ULTRAWIDE
                else -> RenoLensStop.MAIN_1X
            }
            _uiState.value = _uiState.value.copy(
                isFrontCamera = sensor.isFront,
                activeLens = matchingStop,
                currentZoomRatio = matchingStop.targetZoom,
                manualSensorOverrideId = if (sensor.isFront) null else sensor.cameraId,
                isAutoExposure = true,
                evStops = 0.0f
            )
        }
        cameraHandler.post { reopenCameraOnHandler() }
    }

    fun setPinchZoom(zoomFactor: Float) {
        val state = _uiState.value
        if (state.isFrontCamera) return
        val route = activeRoute ?: return

        val baseOptical = when {
            state.manualSensorOverrideId != null -> 1.0f
            route.strategy != OpenStrategy.LOGICAL_ZOOM_RATIO &&
                (state.activeLens == RenoLensStop.PERISCOPE_3X || state.activeLens == RenoLensStop.PERISCOPE_6X) -> 3.0f
            route.strategy != OpenStrategy.LOGICAL_ZOOM_RATIO &&
                state.activeLens == RenoLensStop.ULTRAWIDE -> 0.6f
            else -> 1.0f
        }

        val nextUiZoom = (state.currentZoomRatio * zoomFactor).coerceIn(state.minZoomRatio, 18.0f)

        if (state.manualSensorOverrideId == null && periscopeTeleSensorId != null) {
            if (baseOptical < 2.9f && nextUiZoom >= 3.0f) {
                selectLens(RenoLensStop.PERISCOPE_3X)
                return
            } else if (baseOptical >= 2.9f && nextUiZoom < 2.85f) {
                selectLens(RenoLensStop.PORTRAIT_2X)
                return
            }
        }

        val nextSensorZoom = (nextUiZoom / baseOptical).coerceIn(
            if (route.strategy == OpenStrategy.LOGICAL_ZOOM_RATIO) logicalMinZoom else 1.0f,
            10.0f
        )
        activeRoute = route.copy(sensorZoomFactor = nextSensorZoom)

        val nearestStop = when {
            nextUiZoom < 0.85f -> RenoLensStop.ULTRAWIDE
            nextUiZoom < 1.65f -> RenoLensStop.MAIN_1X
            nextUiZoom < 2.75f -> RenoLensStop.PORTRAIT_2X
            nextUiZoom < 4.8f -> RenoLensStop.PERISCOPE_3X
            else -> RenoLensStop.PERISCOPE_6X
        }
        _uiState.value = state.copy(
            currentZoomRatio = nextUiZoom,
            activeLens = if (state.manualSensorOverrideId == null) nearestStop else state.activeLens,
            statusNote = String.format(Locale.US, "%.1fx · %s", nextUiZoom, route.badge)
        )
        updateRepeatingPreview()
    }

    fun toggleFrontRear() {
        cameraHandler.removeCallbacks(clearFocusRunnable)
        activeAfRegions = null
        activeAeRegions = null
        val nextFront = !_uiState.value.isFrontCamera
        _uiState.value = _uiState.value.copy(
            isFrontCamera = nextFront,
            manualSensorOverrideId = null,
            isAutoExposure = true,
            evStops = 0.0f
        )
        cameraHandler.post { reopenCameraOnHandler() }
    }

    fun cycleFlash() {
        val next = when (_uiState.value.flashSetting) {
            FlashSetting.OFF -> FlashSetting.AUTO
            FlashSetting.AUTO -> FlashSetting.ON
            FlashSetting.ON -> FlashSetting.TORCH
            FlashSetting.TORCH -> FlashSetting.OFF
        }
        _uiState.value = _uiState.value.copy(flashSetting = next)
        updateRepeatingPreview()
    }

    fun cycleTimer() {
        val next = when (_uiState.value.timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        _uiState.value = _uiState.value.copy(timerSeconds = next)
    }

    fun cycleAspect() {
        val prev = _uiState.value.aspect
        val next = when (prev) {
            CaptureAspect.RATIO_4_3 -> CaptureAspect.RATIO_16_9
            CaptureAspect.RATIO_16_9 -> CaptureAspect.RATIO_1_1
            CaptureAspect.RATIO_1_1 -> CaptureAspect.RATIO_4_3
        }
        _uiState.value = _uiState.value.copy(aspect = next)
        if ((prev == CaptureAspect.RATIO_16_9) != (next == CaptureAspect.RATIO_16_9)) {
            cameraHandler.post { reopenCameraOnHandler() }
        }
    }

    fun toggleGrid() {
        _uiState.value = _uiState.value.copy(showGrid = !_uiState.value.showGrid)
    }

    fun tapToFocus(viewWidth: Int, viewHeight: Int, tapX: Float, tapY: Float) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        cameraHandler.post {
            val chars = activeSensorChars ?: activeOpenChars ?: return@post
            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val isFront = _uiState.value.isFrontCamera

            val nx = (tapX / viewWidth.toFloat()).coerceIn(0f, 1f)
            val ny = (tapY / viewHeight.toFloat()).coerceIn(0f, 1f)
            val mx = if (isFront) 1f - nx else nx

            val (sxNorm, syNorm) = when (sensorOrientation) {
                90 -> Pair(ny, 1f - mx)
                270 -> Pair(1f - ny, mx)
                180 -> Pair(1f - mx, 1f - ny)
                else -> Pair(mx, ny)
            }

            val cx = (activeArray.left + sxNorm * activeArray.width()).toInt()
            val cy = (activeArray.top + syNorm * activeArray.height()).toInt()
            val halfW = (activeArray.width() * 0.07f).toInt().coerceAtLeast(32)
            val halfH = (activeArray.height() * 0.07f).toInt().coerceAtLeast(32)

            val rect = Rect(
                (cx - halfW).coerceIn(activeArray.left, activeArray.right - 16),
                (cy - halfH).coerceIn(activeArray.top, activeArray.bottom - 16),
                (cx + halfW).coerceIn(activeArray.left + 16, activeArray.right),
                (cy + halfH).coerceIn(activeArray.top + 16, activeArray.bottom)
            )
            val metering = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
            activeAfRegions = metering
            activeAeRegions = metering

            val session = captureSession ?: return@post
            val builder = previewRequestBuilder ?: return@post
            apply3AAndZoomToBuilder(builder, isStillCapture = false)
            runCatching {
                session.setRepeatingRequest(builder.build(), null, cameraHandler)
                val triggerBuilder = cameraDevice?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)?.apply {
                    previewSurface?.let { addTarget(it) }
                }
                if (triggerBuilder != null) {
                    apply3AAndZoomToBuilder(triggerBuilder, isStillCapture = false)
                    triggerBuilder.set(
                        CaptureRequest.CONTROL_AF_TRIGGER,
                        CameraMetadata.CONTROL_AF_TRIGGER_START
                    )
                    session.capture(triggerBuilder.build(), null, cameraHandler)
                }
            }

            cameraHandler.removeCallbacks(clearFocusRunnable)
            cameraHandler.postDelayed(clearFocusRunnable, 3500L)
        }
    }

    fun setExposureStops(evStops: Float) {
        val clamped = evStops.coerceIn(_uiState.value.minEvStops, _uiState.value.maxEvStops)
        val isZero = abs(clamped) < 0.05f
        _uiState.value = _uiState.value.copy(
            isAutoExposure = isZero,
            evStops = if (isZero) 0.0f else clamped
        )
        updateRepeatingPreview()
    }

    fun resetAutoExposure() {
        cameraHandler.removeCallbacks(clearFocusRunnable)
        activeAfRegions = null
        activeAeRegions = null
        _uiState.value = _uiState.value.copy(isAutoExposure = true, evStops = 0.0f)
        updateRepeatingPreview()
    }

    fun capturePhoto(
        gradeParams: ColorGradeParams,
        onShutterFlash: () -> Unit,
        onPhotoSaved: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        val state = _uiState.value
        if (state.isCapturing || state.countdownRemaining > 0) return

        if (state.timerSeconds > 0) {
            runCountdownThenCapture(state.timerSeconds, gradeParams, onShutterFlash, onPhotoSaved, onError)
        } else {
            executeImmediateCapture(gradeParams, onShutterFlash, onPhotoSaved, onError)
        }
    }

    private fun runCountdownThenCapture(
        seconds: Int,
        gradeParams: ColorGradeParams,
        onShutterFlash: () -> Unit,
        onPhotoSaved: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        _uiState.value = _uiState.value.copy(countdownRemaining = seconds)
        fun tick(rem: Int) {
            if (rem <= 0) {
                _uiState.value = _uiState.value.copy(countdownRemaining = 0)
                executeImmediateCapture(gradeParams, onShutterFlash, onPhotoSaved, onError)
            } else {
                _uiState.value = _uiState.value.copy(countdownRemaining = rem)
                mainHandler.postDelayed({ tick(rem - 1) }, 1000L)
            }
        }
        tick(seconds)
    }

    private fun executeImmediateCapture(
        gradeParams: ColorGradeParams,
        onShutterFlash: () -> Unit,
        onPhotoSaved: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        val snapshotState = _uiState.value
        _uiState.value = snapshotState.copy(isCapturing = true)
        onShutterFlash()

        cameraHandler.post {
            val device = cameraDevice
            val session = captureSession
            val reader = jpegReader
            val chars = activeSensorChars ?: activeOpenChars
            if (device == null || session == null || reader == null || chars == null) {
                mainHandler.post {
                    _uiState.value = _uiState.value.copy(isCapturing = false)
                    onError("Camera still initializing")
                }
                return@post
            }

            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

            reader.setOnImageAvailableListener({ ir ->
                val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                val jpegBytes: ByteArray = try {
                    val buf = image.planes[0].buffer
                    buf.rewind()
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } finally {
                    runCatching { image.close() }
                }

                saveExecutor.execute {
                    try {
                        val rotation = resolveExifOrSensorRotation(jpegBytes, sensorOrientation)
                        val result = IphoneColorEngine.processAndSaveCapture(
                            context = appContext,
                            jpegBytes = jpegBytes,
                            fallbackRawBitmap = null,
                            rotationDegrees = rotation,
                            mirrorHorizontal = snapshotState.isFrontCamera,
                            aspect = snapshotState.aspect,
                            params = gradeParams,
                            lensLabel = snapshotState.statusNote
                        )
                        mainHandler.post {
                            if (result != null) {
                                _uiState.value = _uiState.value.copy(
                                    isCapturing = false,
                                    lastPhotoUri = result.first,
                                    lastThumbnail = result.second
                                )
                                onPhotoSaved(result.first)
                            } else {
                                _uiState.value = _uiState.value.copy(isCapturing = false)
                                onError("Could not write photo to MediaStore")
                            }
                        }
                    } catch (t: Throwable) {
                        mainHandler.post {
                            _uiState.value = _uiState.value.copy(isCapturing = false)
                            onError(t.message ?: "Save error")
                        }
                    }
                }
            }, cameraHandler)

            try {
                val stillBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                }
                apply3AAndZoomToBuilder(stillBuilder, isStillCapture = true)
                session.capture(
                    stillBuilder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) = Unit
                    },
                    cameraHandler
                )
            } catch (t: Throwable) {
                mainHandler.post {
                    _uiState.value = _uiState.value.copy(isCapturing = false)
                    onError("Shutter error: ${t.message}")
                }
            }
        }
    }

    private fun resolveExifOrSensorRotation(jpegBytes: ByteArray, sensorOrientation: Int): Int {
        return runCatching {
            val exif = ExifInterface(ByteArrayInputStream(jpegBytes))
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270
                else -> {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
                    if (bounds.outWidth > bounds.outHeight) sensorOrientation else 0
                }
            }
        }.getOrDefault(sensorOrientation)
    }

    private fun closeCurrentSessionOnHandler() {
        try {
            openCloseLock.acquire()
            runCatching { captureSession?.close() }
            captureSession = null
            runCatching { cameraDevice?.close() }
            cameraDevice = null
            runCatching { previewSurface?.release() }
            previewSurface = null
            runCatching { jpegReader?.close() }
            jpegReader = null
            previewRequestBuilder = null
        } finally {
            openCloseLock.release()
        }
    }

    fun pauseCamera() {
        mainHandler.removeCallbacksAndMessages(null)
        cameraHandler.removeCallbacks(clearFocusRunnable)
        cameraHandler.post {
            closeCurrentSessionOnHandler()
        }
        _uiState.value = _uiState.value.copy(
            isReady = false,
            isCapturing = false,
            countdownRemaining = 0
        )
    }

    fun release() {
        pauseCamera()
        thermalGuardian.stop()
        cameraHandler.post {
            runCatching { cameraThread.quitSafely() }
        }
        saveExecutor.shutdown()
    }
}
