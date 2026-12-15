package com.vinyas.irenocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Range
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

data class CameraUiState(
    val isReady: Boolean = false,
    val isFrontCamera: Boolean = false,
    val activeLens: RenoLensStop = RenoLensStop.MAIN_1X,
    val currentZoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 0.6f,
    val maxZoomRatio: Float = 15.0f,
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
    val hardwareTopologyNote: String = "Probing Camera2 sensors..."
)

private enum class LensBindStrategy {
    TOP_DEDICATED_CAMERA,
    PHYSICAL_SUB_CAMERA,
    LOGICAL_ZOOM_RATIO
}

private data class ResolvedLensRoute(
    val strategy: LensBindStrategy,
    val topCameraId: String?,
    val physicalSubCameraId: String?,
    val zoomToApply: Float,
    val routeBadge: String
)

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class RenoCameraController(
    private val appContext: Context,
    val thermalGuardian: ThermalGuardian
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "iRenoCam-Capture").apply {
            priority = Thread.NORM_PRIORITY
        }
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var imageCaptureUseCase: ImageCapture? = null
    private var boundPreviewView: PreviewView? = null
    private var boundLifecycleOwner: LifecycleOwner? = null

    private var mainLogicalBackId: String = "0"
    private var topUltrawideId: String? = null
    private var topTelephotoId: String? = null
    private var physUltrawideId: String? = null
    private var physMainId: String? = null
    private var physTelephotoId: String? = null
    private var logicalBackMinZoom: Float = 1.0f
    private var logicalBackMaxZoom: Float = 10.0f

    private val blockedTopCameraIds = mutableSetOf<String>()
    private val blockedPhysicalSubIds = mutableSetOf<String>()
    private var preferLogicalForTele: Boolean = false
    private var currentRoute: ResolvedLensRoute? = null

    private var cameraStateObserver: Observer<CameraState>? = null
    private var zoomStateObserver: Observer<ZoomState>? = null

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    init {
        captureExecutor.execute {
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

    fun attachAndBind(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        boundLifecycleOwner = lifecycleOwner
        boundPreviewView = previewView
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            cameraProvider = provider
            discoverRenoHardwareLenses(provider)
            bindUseCases()
        }, ContextCompat.getMainExecutor(appContext))
    }

    private data class SensorEntry(
        val id: String,
        val focalMm: Float,
        val eq35mm: Float
    )

    private fun readSensorEntry(camId: String): SensorEntry? {
        return runCatching {
            val chars = cameraManager.getCameraCharacteristics(camId)
            val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val focal = if (focals != null && focals.isNotEmpty()) focals[0] else return null
            val eq35 = if (sensorSize != null && sensorSize.width > 0.5f) {
                (focal * 36.0f) / sensorSize.width
            } else {
                focal * 4.5f
            }
            SensorEntry(camId, focal, eq35)
        }.getOrNull()
    }

    private fun discoverRenoHardwareLenses(provider: ProcessCameraProvider) {
        topUltrawideId = null
        topTelephotoId = null
        physUltrawideId = null
        physMainId = null
        physTelephotoId = null

        val summaryParts = mutableListOf<String>()

        runCatching {
            val backInfos = provider.availableCameraInfos.filter { info ->
                Camera2CameraInfo.from(info)
                    .getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }

            val topEntries = mutableListOf<SensorEntry>()
            for (info in backInfos) {
                val id = Camera2CameraInfo.from(info).cameraId
                readSensorEntry(id)?.let { topEntries.add(it) }
            }

            if (topEntries.isNotEmpty()) {
                mainLogicalBackId = topEntries.firstOrNull { it.id == "0" }?.id ?: topEntries.first().id
            }
            val mainEntry = topEntries.firstOrNull { it.id == mainLogicalBackId }
            val mainFocal = mainEntry?.focalMm ?: 5.5f

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val mainChars = cameraManager.getCameraCharacteristics(mainLogicalBackId)
                val zRange = mainChars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (zRange != null) {
                    logicalBackMinZoom = zRange.lower
                    logicalBackMaxZoom = zRange.upper
                }
            }

            for (entry in topEntries) {
                summaryParts.add("Cam${entry.id}:${String.format(Locale.US, "%.1fmm", entry.focalMm)}")
                if (entry.id == mainLogicalBackId) continue
                if (entry.focalMm < 3.6f || entry.eq35mm < 20.5f || entry.focalMm < mainFocal * 0.78f) {
                    if (topUltrawideId == null) topUltrawideId = entry.id
                } else if (entry.focalMm > 8.0f || entry.eq35mm > 45.0f || entry.focalMm > mainFocal * 1.55f) {
                    if (topTelephotoId == null) topTelephotoId = entry.id
                }
            }

            val mainChars = cameraManager.getCameraCharacteristics(mainLogicalBackId)
            val physIds = mainChars.physicalCameraIds
            if (physIds.isNotEmpty()) {
                val physEntries = physIds.mapNotNull { readSensorEntry(it) }
                    .sortedBy { it.focalMm }
                val physDesc = physEntries.joinToString(",") {
                    "${it.id}=${String.format(Locale.US, "%.1fmm", it.focalMm)}"
                }
                summaryParts.add("Phys[$physDesc]")

                for (pe in physEntries) {
                    when {
                        pe.focalMm < 3.6f || pe.eq35mm < 20.5f || pe.focalMm < mainFocal * 0.78f -> {
                            if (physUltrawideId == null) physUltrawideId = pe.id
                        }
                        pe.focalMm > 8.0f || pe.eq35mm > 45.0f || pe.focalMm > mainFocal * 1.55f -> {
                            physTelephotoId = pe.id
                        }
                        else -> {
                            if (physMainId == null) physMainId = pe.id
                        }
                    }
                }
            }
        }

        val hasUw = logicalBackMinZoom < 0.85f || topUltrawideId != null || physUltrawideId != null
        _uiState.value = _uiState.value.copy(
            hasUltrawide = hasUw,
            minZoomRatio = if (hasUw) 0.6f else 1.0f,
            maxZoomRatio = logicalBackMaxZoom.coerceAtLeast(10.0f),
            hardwareTopologyNote = if (summaryParts.isEmpty()) {
                "Standard Camera2 HAL"
            } else {
                summaryParts.joinToString(" | ")
            }
        )
    }

    private fun resolveRearRoute(stop: RenoLensStop): ResolvedLensRoute {
        return when (stop) {
            RenoLensStop.ULTRAWIDE -> {
                when {
                    logicalBackMinZoom <= 0.75f -> ResolvedLensRoute(
                        strategy = LensBindStrategy.LOGICAL_ZOOM_RATIO,
                        topCameraId = mainLogicalBackId,
                        physicalSubCameraId = null,
                        zoomToApply = logicalBackMinZoom.coerceAtLeast(0.55f),
                        routeBadge = "Logical ${String.format(Locale.US, "%.1fx", logicalBackMinZoom)}"
                    )
                    topUltrawideId != null && !blockedTopCameraIds.contains(topUltrawideId) -> ResolvedLensRoute(
                        strategy = LensBindStrategy.TOP_DEDICATED_CAMERA,
                        topCameraId = topUltrawideId,
                        physicalSubCameraId = null,
                        zoomToApply = 1.0f,
                        routeBadge = "Cam #$topUltrawideId"
                    )
                    physUltrawideId != null && !blockedPhysicalSubIds.contains(physUltrawideId) -> ResolvedLensRoute(
                        strategy = LensBindStrategy.PHYSICAL_SUB_CAMERA,
                        topCameraId = mainLogicalBackId,
                        physicalSubCameraId = physUltrawideId,
                        zoomToApply = 1.0f,
                        routeBadge = "Phys #$physUltrawideId"
                    )
                    else -> ResolvedLensRoute(
                        strategy = LensBindStrategy.LOGICAL_ZOOM_RATIO,
                        topCameraId = mainLogicalBackId,
                        physicalSubCameraId = null,
                        zoomToApply = logicalBackMinZoom,
                        routeBadge = "Main Wide"
                    )
                }
            }

            RenoLensStop.MAIN_1X -> ResolvedLensRoute(
                strategy = LensBindStrategy.LOGICAL_ZOOM_RATIO,
                topCameraId = mainLogicalBackId,
                physicalSubCameraId = null,
                zoomToApply = 1.0f,
                routeBadge = "IMX890 OIS"
            )

            RenoLensStop.PORTRAIT_2X -> ResolvedLensRoute(
                strategy = LensBindStrategy.LOGICAL_ZOOM_RATIO,
                topCameraId = mainLogicalBackId,
                physicalSubCameraId = null,
                zoomToApply = 2.0f,
                routeBadge = "In-Sensor 2x"
            )

            RenoLensStop.PERISCOPE_3X, RenoLensStop.PERISCOPE_6X -> {
                val teleCrop = if (stop == RenoLensStop.PERISCOPE_6X) 2.0f else 1.0f
                val logicalTarget = if (stop == RenoLensStop.PERISCOPE_6X) 6.0f else 3.0f
                when {
                    !preferLogicalForTele &&
                        topTelephotoId != null &&
                        !blockedTopCameraIds.contains(topTelephotoId) -> ResolvedLensRoute(
                        strategy = LensBindStrategy.TOP_DEDICATED_CAMERA,
                        topCameraId = topTelephotoId,
                        physicalSubCameraId = null,
                        zoomToApply = teleCrop,
                        routeBadge = "OV64B Cam #$topTelephotoId"
                    )
                    !preferLogicalForTele &&
                        physTelephotoId != null &&
                        !blockedPhysicalSubIds.contains(physTelephotoId) -> ResolvedLensRoute(
                        strategy = LensBindStrategy.PHYSICAL_SUB_CAMERA,
                        topCameraId = mainLogicalBackId,
                        physicalSubCameraId = physTelephotoId,
                        zoomToApply = teleCrop,
                        routeBadge = "OV64B Phys #$physTelephotoId"
                    )
                    else -> ResolvedLensRoute(
                        strategy = LensBindStrategy.LOGICAL_ZOOM_RATIO,
                        topCameraId = mainLogicalBackId,
                        physicalSubCameraId = null,
                        zoomToApply = logicalTarget,
                        routeBadge = "Logical ${logicalTarget.toInt()}x"
                    )
                }
            }
        }
    }

    private fun findOptimalAutoExposureFpsRange(cameraId: String): Range<Int>? {
        return runCatching {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?: return null
            ranges
                .filter { it.upper == 30 && it.lower <= 15 }
                .minByOrNull { it.lower }
        }.getOrNull()
    }

    fun bindUseCases() {
        val provider = cameraProvider ?: return
        val lifecycleOwner = boundLifecycleOwner ?: return
        val previewView = boundPreviewView ?: return
        val state = _uiState.value

        detachObservers()
        provider.unbindAll()

        val route = if (state.isFrontCamera) null else resolveRearRoute(state.activeLens)
        currentRoute = route

        val aspectStrategy = if (state.aspect == CaptureAspect.RATIO_16_9) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }

        val previewBuilder = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .build()
            )

        val targetCaptureSize = if (state.aspect == CaptureAspect.RATIO_16_9) {
            Size(4096, 2304)
        } else {
            Size(4096, 3072)
        }

        val captureBuilder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            targetCaptureSize,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                        )
                    )
                    .build()
            )
            .setFlashMode(toCameraXFlashMode(state.flashSetting))

        val previewExtender = Camera2Interop.Extender(previewBuilder)
        val captureExtender = Camera2Interop.Extender(captureBuilder)

        val targetCamIdForChars = route?.topCameraId ?: mainLogicalBackId
        if (!state.isFrontCamera) {
            findOptimalAutoExposureFpsRange(targetCamIdForChars)?.let { variableAeRange ->
                previewExtender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    variableAeRange
                )
            }
        }

        if (route?.strategy == LensBindStrategy.PHYSICAL_SUB_CAMERA &&
            route.physicalSubCameraId != null
        ) {
            previewExtender.setPhysicalCameraId(route.physicalSubCameraId)
            captureExtender.setPhysicalCameraId(route.physicalSubCameraId)
        }

        val preview = previewBuilder.build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }
        val imageCapture = captureBuilder.build()

        val selector = buildCameraSelector(
            isFront = state.isFrontCamera,
            specificTopBackId = if (route?.strategy == LensBindStrategy.TOP_DEDICATED_CAMERA) {
                route.topCameraId
            } else {
                null
            }
        )

        val camera = runCatching {
            provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
        }.getOrElse {
            if (route?.strategy == LensBindStrategy.TOP_DEDICATED_CAMERA && route.topCameraId != null) {
                blockedTopCameraIds.add(route.topCameraId)
                bindUseCases()
                return
            }
            if (route?.strategy == LensBindStrategy.PHYSICAL_SUB_CAMERA && route.physicalSubCameraId != null) {
                blockedPhysicalSubIds.add(route.physicalSubCameraId)
                bindUseCases()
                return
            }
            return
        }

        activeCamera = camera
        imageCaptureUseCase = imageCapture

        val stateObs = Observer<CameraState> { camState ->
            if (camState.error != null && route != null) {
                when (route.strategy) {
                    LensBindStrategy.PHYSICAL_SUB_CAMERA -> {
                        route.physicalSubCameraId?.let { blockedPhysicalSubIds.add(it) }
                        mainHandler.post { bindUseCases() }
                    }
                    LensBindStrategy.TOP_DEDICATED_CAMERA -> {
                        route.topCameraId?.let { blockedTopCameraIds.add(it) }
                        mainHandler.post { bindUseCases() }
                    }
                    LensBindStrategy.LOGICAL_ZOOM_RATIO -> Unit
                }
            }
        }
        cameraStateObserver = stateObs
        camera.cameraInfo.cameraState.observe(lifecycleOwner, stateObs)

        val targetZoomToSet = route?.zoomToApply ?: 1.0f
        camera.cameraControl.setZoomRatio(targetZoomToSet)

        var initialZoomVerified = false
        val zObs = Observer<ZoomState> { zState ->
            if (zState != null) {
                if (!state.isFrontCamera && route?.strategy == LensBindStrategy.LOGICAL_ZOOM_RATIO) {
                    logicalBackMinZoom = zState.minZoomRatio
                    logicalBackMaxZoom = zState.maxZoomRatio
                }
                if (!initialZoomVerified && zState.maxZoomRatio > 1.01f) {
                    initialZoomVerified = true
                    val desired = targetZoomToSet.coerceIn(zState.minZoomRatio, zState.maxZoomRatio)
                    if (kotlin.math.abs(zState.zoomRatio - desired) > 0.05f) {
                        camera.cameraControl.setZoomRatio(desired)
                    }
                }
            }
        }
        zoomStateObserver = zObs
        camera.cameraInfo.zoomState.observe(lifecycleOwner, zObs)

        camera.cameraControl.enableTorch(state.flashSetting == FlashSetting.TORCH)

        val expState = camera.cameraInfo.exposureState
        val step = expState.exposureCompensationStep.toFloat().let { if (it <= 0f) 0.1667f else it }
        val minEv = (expState.exposureCompensationRange.lower * step).coerceAtLeast(-3.0f)
        val maxEv = (expState.exposureCompensationRange.upper * step).coerceAtMost(3.0f)
        if (state.isAutoExposure) {
            if (expState.isExposureCompensationSupported) {
                camera.cameraControl.setExposureCompensationIndex(0)
            }
        } else {
            applyExposureStopsInternal(camera, state.evStops.coerceIn(minEv, maxEv))
        }

        val displayZoom = if (state.isFrontCamera) 1.0f else state.activeLens.targetZoom
        val statusLabel = if (state.isFrontCamera) {
            "32MP · IMX709 Selfie"
        } else {
            "${state.activeLens.hardwareSpec} · ${route?.routeBadge ?: ""}"
        }

        _uiState.value = _uiState.value.copy(
            isReady = true,
            currentZoomRatio = displayZoom,
            minEvStops = minEv,
            maxEvStops = maxEv,
            statusNote = statusLabel
        )
    }

    private fun detachObservers() {
        val cam = activeCamera ?: return
        cameraStateObserver?.let { cam.cameraInfo.cameraState.removeObserver(it) }
        zoomStateObserver?.let { cam.cameraInfo.zoomState.removeObserver(it) }
        cameraStateObserver = null
        zoomStateObserver = null
    }

    private fun buildCameraSelector(isFront: Boolean, specificTopBackId: String?): CameraSelector {
        if (isFront) return CameraSelector.DEFAULT_FRONT_CAMERA
        if (specificTopBackId == null) return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder()
            .addCameraFilter { cameraInfos: List<CameraInfo> ->
                val matched = cameraInfos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == specificTopBackId }
                        .getOrDefault(false)
                }
                matched.ifEmpty { cameraInfos }
            }
            .build()
    }

    fun selectLens(stop: RenoLensStop, onModeNote: ((String) -> Unit)? = null) {
        val prev = _uiState.value
        if (prev.isFrontCamera) return

        val hasDirectTele = (topTelephotoId != null && !blockedTopCameraIds.contains(topTelephotoId)) ||
            (physTelephotoId != null && !blockedPhysicalSubIds.contains(physTelephotoId))

        if (stop == prev.activeLens &&
            (stop == RenoLensStop.PERISCOPE_3X || stop == RenoLensStop.PERISCOPE_6X) &&
            hasDirectTele
        ) {
            preferLogicalForTele = !preferLogicalForTele
            onModeNote?.invoke(
                if (preferLogicalForTele) {
                    "Telephoto switched to Logical Multi-Camera Zoom"
                } else {
                    "Telephoto locked to Direct OV64B Periscope Sensor"
                }
            )
            bindUseCases()
            return
        }

        val nextRoute = resolveRearRoute(stop)
        val prevRoute = currentRoute

        _uiState.value = prev.copy(
            activeLens = stop,
            currentZoomRatio = stop.targetZoom,
            isAutoExposure = true,
            evStops = 0.0f,
            statusNote = "${stop.hardwareSpec} · ${nextRoute.routeBadge}"
        )

        val sameUnderlyingSession = prevRoute != null &&
            prevRoute.strategy == nextRoute.strategy &&
            prevRoute.topCameraId == nextRoute.topCameraId &&
            prevRoute.physicalSubCameraId == nextRoute.physicalSubCameraId

        if (sameUnderlyingSession && activeCamera != null) {
            currentRoute = nextRoute
            val cam = activeCamera!!
            cam.cameraControl.cancelFocusAndMetering()
            if (cam.cameraInfo.exposureState.isExposureCompensationSupported) {
                cam.cameraControl.setExposureCompensationIndex(0)
            }
            cam.cameraControl.setZoomRatio(nextRoute.zoomToApply)
        } else {
            bindUseCases()
        }
    }

    fun setPinchZoom(zoomFactor: Float) {
        val cam = activeCamera ?: return
        val state = _uiState.value
        if (state.isFrontCamera) return

        val route = currentRoute
        if (route != null && route.strategy != LensBindStrategy.LOGICAL_ZOOM_RATIO) {
            val zState = cam.cameraInfo.zoomState.value ?: return
            val baseOptical = if (state.activeLens == RenoLensStop.ULTRAWIDE) 0.6f else 3.0f
            val curSensorZoom = (state.currentZoomRatio / baseOptical).coerceAtLeast(1.0f)
            val nextSensorZoom = (curSensorZoom * zoomFactor).coerceIn(1.0f, zState.maxZoomRatio.coerceAtMost(6.0f))

            if (baseOptical >= 3.0f && curSensorZoom <= 1.03f && zoomFactor < 0.94f) {
                selectLens(RenoLensStop.PORTRAIT_2X)
                return
            }
            cam.cameraControl.setZoomRatio(nextSensorZoom)
            val effectiveUiZoom = baseOptical * nextSensorZoom
            val stop = if (baseOptical >= 3.0f && effectiveUiZoom >= 5.2f) {
                RenoLensStop.PERISCOPE_6X
            } else {
                state.activeLens
            }
            _uiState.value = state.copy(
                currentZoomRatio = effectiveUiZoom,
                activeLens = stop,
                statusNote = String.format(Locale.US, "%.1fx · %s", effectiveUiZoom, route.routeBadge)
            )
            return
        }

        val zState = cam.cameraInfo.zoomState.value ?: return
        val newZoom = (state.currentZoomRatio * zoomFactor)
            .coerceIn(zState.minZoomRatio, zState.maxZoomRatio.coerceAtMost(15f))

        val hasDirectTele = !preferLogicalForTele && (
            (topTelephotoId != null && !blockedTopCameraIds.contains(topTelephotoId)) ||
                (physTelephotoId != null && !blockedPhysicalSubIds.contains(physTelephotoId))
            )
        if (hasDirectTele && state.currentZoomRatio < 2.95f && newZoom >= 3.0f) {
            selectLens(RenoLensStop.PERISCOPE_3X)
            return
        }

        cam.cameraControl.setZoomRatio(newZoom)

        val nearestStop = when {
            newZoom < 0.85f -> RenoLensStop.ULTRAWIDE
            newZoom < 1.65f -> RenoLensStop.MAIN_1X
            newZoom < 2.75f -> RenoLensStop.PORTRAIT_2X
            newZoom < 4.8f -> RenoLensStop.PERISCOPE_3X
            else -> RenoLensStop.PERISCOPE_6X
        }
        _uiState.value = state.copy(
            currentZoomRatio = newZoom,
            activeLens = nearestStop,
            statusNote = String.format(Locale.US, "%.1fx · %s", newZoom, nearestStop.hardwareSpec)
        )
    }

    fun toggleFrontRear() {
        val nextFront = !_uiState.value.isFrontCamera
        _uiState.value = _uiState.value.copy(
            isFrontCamera = nextFront,
            isAutoExposure = true,
            evStops = 0.0f
        )
        bindUseCases()
    }

    fun cycleFlash() {
        val next = when (_uiState.value.flashSetting) {
            FlashSetting.OFF -> FlashSetting.AUTO
            FlashSetting.AUTO -> FlashSetting.ON
            FlashSetting.ON -> FlashSetting.TORCH
            FlashSetting.TORCH -> FlashSetting.OFF
        }
        _uiState.value = _uiState.value.copy(flashSetting = next)
        imageCaptureUseCase?.flashMode = toCameraXFlashMode(next)
        activeCamera?.cameraControl?.enableTorch(next == FlashSetting.TORCH)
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
        val prevIs169 = prev == CaptureAspect.RATIO_16_9
        val nextIs169 = next == CaptureAspect.RATIO_16_9
        if (prevIs169 != nextIs169) {
            bindUseCases()
        }
    }

    fun toggleGrid() {
        _uiState.value = _uiState.value.copy(showGrid = !_uiState.value.showGrid)
    }

    fun tapToFocus(previewView: PreviewView, x: Float, y: Float) {
        val cam = activeCamera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
        )
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun setExposureStops(evStops: Float) {
        val cam = activeCamera ?: return
        val clamped = evStops.coerceIn(_uiState.value.minEvStops, _uiState.value.maxEvStops)
        val isZero = kotlin.math.abs(clamped) < 0.05f
        _uiState.value = _uiState.value.copy(
            isAutoExposure = isZero,
            evStops = if (isZero) 0.0f else clamped
        )
        applyExposureStopsInternal(cam, if (isZero) 0.0f else clamped)
    }

    fun resetAutoExposure() {
        val cam = activeCamera ?: return
        _uiState.value = _uiState.value.copy(isAutoExposure = true, evStops = 0.0f)
        cam.cameraControl.cancelFocusAndMetering()
        if (cam.cameraInfo.exposureState.isExposureCompensationSupported) {
            cam.cameraControl.setExposureCompensationIndex(0)
        }
    }

    private fun applyExposureStopsInternal(camera: Camera, evStops: Float) {
        val expState = camera.cameraInfo.exposureState
        if (!expState.isExposureCompensationSupported) return
        val step = expState.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val index = (evStops / step).roundToInt().coerceIn(
            expState.exposureCompensationRange.lower,
            expState.exposureCompensationRange.upper
        )
        camera.cameraControl.setExposureCompensationIndex(index)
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
        val imageCapture = imageCaptureUseCase ?: run {
            onError("Camera still initializing")
            return
        }
        val snapshotState = _uiState.value
        _uiState.value = snapshotState.copy(isCapturing = true)
        onShutterFlash()

        imageCapture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    var jpegBytes: ByteArray? = null
                    var fallbackBitmap: Bitmap? = null
                    val rotation = image.imageInfo.rotationDegrees

                    try {
                        if (image.format == ImageFormat.JPEG && image.planes.isNotEmpty()) {
                            val buffer = image.planes[0].buffer
                            buffer.rewind()
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            jpegBytes = bytes
                        } else {
                            fallbackBitmap = runCatching { image.toBitmap() }.getOrNull()
                        }
                    } finally {
                        runCatching { image.close() }
                    }

                    try {
                        val result = IphoneColorEngine.processAndSaveCapture(
                            context = appContext,
                            jpegBytes = jpegBytes,
                            fallbackRawBitmap = fallbackBitmap,
                            rotationDegrees = rotation,
                            mirrorHorizontal = snapshotState.isFrontCamera,
                            aspect = snapshotState.aspect,
                            params = gradeParams,
                            lensLabel = if (snapshotState.isFrontCamera) {
                                "32MP Front"
                            } else {
                                snapshotState.activeLens.hardwareSpec
                            }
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
                            onError(t.message ?: "Photo processing error")
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    mainHandler.post {
                        _uiState.value = _uiState.value.copy(isCapturing = false)
                        onError("Capture error: ${exception.message ?: exception.imageCaptureError}")
                    }
                }
            }
        )
    }

    fun pauseCamera() {
        mainHandler.removeCallbacksAndMessages(null)
        detachObservers()
        runCatching { cameraProvider?.unbindAll() }
        activeCamera = null
        _uiState.value = _uiState.value.copy(isCapturing = false, countdownRemaining = 0)
    }

    fun release() {
        pauseCamera()
        thermalGuardian.stop()
        captureExecutor.shutdown()
    }

    private fun toCameraXFlashMode(setting: FlashSetting): Int = when (setting) {
        FlashSetting.OFF, FlashSetting.TORCH -> ImageCapture.FLASH_MODE_OFF
        FlashSetting.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashSetting.ON -> ImageCapture.FLASH_MODE_ON
    }
}
