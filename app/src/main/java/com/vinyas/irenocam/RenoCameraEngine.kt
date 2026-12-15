package com.vinyas.irenocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Range
import androidx.annotation.RequiresApi
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalZeroShutterLag
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class ThermalTier(val badge: String, val maxFps: Int) {
    COOL("Cool · 30fps", 30),
    WARM_ECO("Eco · 24fps", 24),
    THERMAL_GUARD("Guard · 15fps", 15)
}

data class ThermalSnapshot(
    val tempCelsius: Float = 33.0f,
    val tier: ThermalTier = ThermalTier.COOL,
    val isIdleStandby: Boolean = false,
    val activeFps: Int = 30
)

class ThermalGuardian(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    private var batteryTempC: Float = 33.0f
    private var osThermalStatus: Int = 0
    private var isIdle: Boolean = false
    private var started: Boolean = false

    private val _state = MutableStateFlow(ThermalSnapshot())
    val state: StateFlow<ThermalSnapshot> = _state.asStateFlow()

    var onTargetFpsChanged: ((Int) -> Unit)? = null

    private val idleRunnable = Runnable {
        if (!isIdle) {
            isIdle = true
            recompute()
        }
    }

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
        isIdle = false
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
        resetIdleTimer()
        recompute()
    }

    fun stop() {
        if (!started) return
        started = false
        mainHandler.removeCallbacks(idleRunnable)
        runCatching { context.unregisterReceiver(batteryReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            unregisterQThermalListener()
        }
    }

    fun notifyUserInteraction() {
        val wasIdle = isIdle
        isIdle = false
        resetIdleTimer()
        if (wasIdle) {
            recompute()
        }
    }

    private fun resetIdleTimer() {
        mainHandler.removeCallbacks(idleRunnable)
        mainHandler.postDelayed(idleRunnable, IDLE_TIMEOUT_MS)
    }

    @RequiresApi(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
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
        val fps = if (isIdle) 15 else tier.maxFps
        val prevFps = _state.value.activeFps
        _state.value = ThermalSnapshot(
            tempCelsius = batteryTempC,
            tier = tier,
            isIdleStandby = isIdle,
            activeFps = fps
        )
        if (fps != prevFps) {
            onTargetFpsChanged?.invoke(fps)
        }
    }

    companion object {
        private const val IDLE_TIMEOUT_MS = 30_000L
    }
}

enum class RenoLensStop(
    val label: String,
    val targetZoom: Float,
    val hardwareSpec: String
) {
    ULTRAWIDE("0.6", 0.6f, "16mm · IMX355 Ultrawide"),
    MAIN_1X("1x", 1.0f, "24mm · IMX890 OIS"),
    PORTRAIT_2X("2x", 2.0f, "48mm · Optical Crop"),
    PERISCOPE_3X("3x", 3.0f, "71mm · OV64B Periscope OIS"),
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
    val maxZoomRatio: Float = 10.0f,
    val flashSetting: FlashSetting = FlashSetting.OFF,
    val timerSeconds: Int = 0,
    val showGrid: Boolean = true,
    val aspect: CaptureAspect = CaptureAspect.RATIO_4_3,
    val evStops: Float = DEFAULT_IPHONE_EV_BIAS,
    val minEvStops: Float = -2.0f,
    val maxEvStops: Float = 2.0f,
    val isCapturing: Boolean = false,
    val countdownRemaining: Int = 0,
    val lastPhotoUri: Uri? = null,
    val lastThumbnail: Bitmap? = null,
    val statusNote: String = "24mm · IMX890 OIS"
) {
    companion object {
        const val DEFAULT_IPHONE_EV_BIAS = -0.25f
    }
}

@androidx.annotation.OptIn(
    ExperimentalCamera2Interop::class,
    ExperimentalZeroShutterLag::class
)
class RenoCameraController(
    private val appContext: Context,
    val thermalGuardian: ThermalGuardian
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "iRenoCam-GPU-Worker").apply {
            priority = Thread.NORM_PRIORITY
        }
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageCaptureUseCase: ImageCapture? = null
    private var boundPreviewView: PreviewView? = null
    private var boundLifecycleOwner: LifecycleOwner? = null

    private var logicalBackMinZoom: Float = 1.0f
    private var dedicatedUltrawideId: String? = null
    private var dedicatedTelephotoId: String? = null
    private var activePhysicalCameraIdOverride: String? = null

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    init {
        thermalGuardian.onTargetFpsChanged = { newFps ->
            applyLiveFpsThrottle(newFps)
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

    private fun discoverRenoHardwareLenses(provider: ProcessCameraProvider) {
        dedicatedUltrawideId = null
        dedicatedTelephotoId = null

        runCatching {
            val backInfos = provider.availableCameraInfos.filter { info ->
                Camera2CameraInfo.from(info)
                    .getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            for (info in backInfos) {
                val c2 = Camera2CameraInfo.from(info)
                val camId = c2.cameraId
                val focals = c2.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
                )
                val sensorSize = c2.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
                )
                if (focals != null && focals.isNotEmpty() && sensorSize != null && sensorSize.width > 0f) {
                    val eq35mm = (focals[0] * 36.0f) / sensorSize.width
                    if (eq35mm < 19.5f && camId != "0") {
                        dedicatedUltrawideId = camId
                    } else if (eq35mm > 52.0f && camId != "0") {
                        dedicatedTelephotoId = camId
                    }
                }
            }
        }
    }

    fun bindUseCases() {
        val provider = cameraProvider ?: return
        val lifecycleOwner = boundLifecycleOwner ?: return
        val previewView = boundPreviewView ?: return
        val state = _uiState.value

        provider.unbindAll()

        val aspectStrategy = if (state.aspect == CaptureAspect.RATIO_16_9) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }

        val targetFps = thermalGuardian.state.value.activeFps

        val previewBuilder = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .build()
            )

        Camera2Interop.Extender(previewBuilder)
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(targetFps, targetFps)
            )
            .setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            )

        val preview = previewBuilder.build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }

        val captureBuilder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .build()
            )
            .setFlashMode(toCameraXFlashMode(state.flashSetting))

        Camera2Interop.Extender(captureBuilder)
            .setCaptureRequestOption(
                CaptureRequest.EDGE_MODE,
                CameraMetadata.EDGE_MODE_FAST
            )
            .setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CameraMetadata.NOISE_REDUCTION_MODE_FAST
            )
            .setCaptureRequestOption(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST
            )
            .setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            )

        val imageCapture = captureBuilder.build()

        val selector = buildCameraSelector(state.isFrontCamera, activePhysicalCameraIdOverride)

        val camera = runCatching {
            provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
        }.getOrElse {
            activePhysicalCameraIdOverride = null
            val fallbackSelector = if (state.isFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            runCatching {
                provider.bindToLifecycle(lifecycleOwner, fallbackSelector, preview, imageCapture)
            }.getOrNull()
        } ?: return

        activeCamera = camera
        previewUseCase = preview
        imageCaptureUseCase = imageCapture

        val zoomState = camera.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1.0f
        val maxZ = (zoomState?.maxZoomRatio ?: 10.0f).coerceAtLeast(6.0f)
        if (!state.isFrontCamera && activePhysicalCameraIdOverride == null) {
            logicalBackMinZoom = minZ
        }

        val desiredZoom = if (state.isFrontCamera || activePhysicalCameraIdOverride != null) {
            1.0f
        } else {
            state.activeLens.targetZoom.coerceIn(minZ, maxZ)
        }
        camera.cameraControl.setZoomRatio(desiredZoom)

        camera.cameraControl.enableTorch(state.flashSetting == FlashSetting.TORCH)

        val expState = camera.cameraInfo.exposureState
        val step = expState.exposureCompensationStep.toFloat().let { if (it <= 0f) 0.1667f else it }
        val minEv = (expState.exposureCompensationRange.lower * step).coerceAtLeast(-3.0f)
        val maxEv = (expState.exposureCompensationRange.upper * step).coerceAtMost(3.0f)
        applyExposureStopsInternal(camera, state.evStops.coerceIn(minEv, maxEv))

        _uiState.value = _uiState.value.copy(
            isReady = true,
            currentZoomRatio = if (activePhysicalCameraIdOverride != null) {
                state.activeLens.targetZoom
            } else {
                desiredZoom
            },
            minZoomRatio = if (!state.isFrontCamera && (minZ < 0.9f || dedicatedUltrawideId != null)) {
                0.6f
            } else {
                minZ
            },
            maxZoomRatio = maxZ,
            minEvStops = minEv,
            maxEvStops = maxEv,
            statusNote = if (state.isFrontCamera) {
                "32MP · IMX709 Selfie"
            } else {
                state.activeLens.hardwareSpec
            }
        )
    }

    private fun buildCameraSelector(isFront: Boolean, specificBackId: String?): CameraSelector {
        if (isFront) return CameraSelector.DEFAULT_FRONT_CAMERA
        if (specificBackId == null) return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder()
            .addCameraFilter { cameraInfos: List<CameraInfo> ->
                cameraInfos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == specificBackId }
                        .getOrDefault(false)
                }
            }
            .build()
    }

    fun selectLens(stop: RenoLensStop) {
        thermalGuardian.notifyUserInteraction()
        if (_uiState.value.isFrontCamera) return

        val needDedicatedUw = stop == RenoLensStop.ULTRAWIDE &&
            logicalBackMinZoom >= 0.95f &&
            dedicatedUltrawideId != null

        val targetOverrideId = when {
            needDedicatedUw -> dedicatedUltrawideId
            else -> null
        }

        val requiresRebind = targetOverrideId != activePhysicalCameraIdOverride
        activePhysicalCameraIdOverride = targetOverrideId

        _uiState.value = _uiState.value.copy(
            activeLens = stop,
            currentZoomRatio = stop.targetZoom,
            statusNote = stop.hardwareSpec
        )

        if (requiresRebind) {
            bindUseCases()
        } else {
            val cam = activeCamera ?: return
            val zState = cam.cameraInfo.zoomState.value
            val clamped = stop.targetZoom.coerceIn(
                zState?.minZoomRatio ?: 0.6f,
                zState?.maxZoomRatio ?: 12.0f
            )
            cam.cameraControl.setZoomRatio(clamped)
        }
    }

    fun setPinchZoom(zoomFactor: Float) {
        thermalGuardian.notifyUserInteraction()
        val cam = activeCamera ?: return
        if (activePhysicalCameraIdOverride != null) {
            if (zoomFactor >= 0.98f) {
                activePhysicalCameraIdOverride = null
                _uiState.value = _uiState.value.copy(activeLens = RenoLensStop.MAIN_1X)
                bindUseCases()
            }
            return
        }
        val zState = cam.cameraInfo.zoomState.value ?: return
        val newZoom = (_uiState.value.currentZoomRatio * zoomFactor)
            .coerceIn(zState.minZoomRatio, zState.maxZoomRatio.coerceAtMost(15f))
        cam.cameraControl.setZoomRatio(newZoom)

        val nearestStop = when {
            newZoom < 0.85f -> RenoLensStop.ULTRAWIDE
            newZoom < 1.65f -> RenoLensStop.MAIN_1X
            newZoom < 2.65f -> RenoLensStop.PORTRAIT_2X
            newZoom < 4.8f -> RenoLensStop.PERISCOPE_3X
            else -> RenoLensStop.PERISCOPE_6X
        }
        _uiState.value = _uiState.value.copy(
            currentZoomRatio = newZoom,
            activeLens = nearestStop,
            statusNote = String.format(Locale.US, "%.1fx · %s", newZoom, nearestStop.hardwareSpec)
        )
    }

    fun toggleFrontRear() {
        thermalGuardian.notifyUserInteraction()
        activePhysicalCameraIdOverride = null
        val nextFront = !_uiState.value.isFrontCamera
        _uiState.value = _uiState.value.copy(
            isFrontCamera = nextFront,
            evStops = CameraUiState.DEFAULT_IPHONE_EV_BIAS
        )
        bindUseCases()
    }

    fun cycleFlash() {
        thermalGuardian.notifyUserInteraction()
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
        thermalGuardian.notifyUserInteraction()
        val next = when (_uiState.value.timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        _uiState.value = _uiState.value.copy(timerSeconds = next)
    }

    fun cycleAspect() {
        thermalGuardian.notifyUserInteraction()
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
        thermalGuardian.notifyUserInteraction()
        _uiState.value = _uiState.value.copy(showGrid = !_uiState.value.showGrid)
    }

    fun tapToFocus(previewView: PreviewView, x: Float, y: Float) {
        thermalGuardian.notifyUserInteraction()
        val cam = activeCamera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun setExposureStops(evStops: Float) {
        thermalGuardian.notifyUserInteraction()
        val cam = activeCamera ?: return
        val clamped = evStops.coerceIn(_uiState.value.minEvStops, _uiState.value.maxEvStops)
        _uiState.value = _uiState.value.copy(evStops = clamped)
        applyExposureStopsInternal(cam, clamped)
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

    private fun applyLiveFpsThrottle(fps: Int) {
        val cam = activeCamera ?: return
        runCatching {
            val c2Control = Camera2CameraControl.from(cam.cameraControl)
            val opts = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(fps, fps)
                )
                .build()
            c2Control.setCaptureRequestOptions(opts)
        }
    }

    fun capturePhoto(
        gradeParams: ColorGradeParams,
        onShutterFlash: () -> Unit,
        onPhotoSaved: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        thermalGuardian.notifyUserInteraction()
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
                    try {
                        val buffer = image.planes[0].buffer
                        buffer.rewind()
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val rotation = image.imageInfo.rotationDegrees
                        image.close()

                        val result = IphoneColorEngine.processAndSaveCapture(
                            context = appContext,
                            jpegBytes = bytes,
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
                                onError("GPU save failed")
                            }
                        }
                    } catch (t: Throwable) {
                        runCatching { image.close() }
                        mainHandler.post {
                            _uiState.value = _uiState.value.copy(isCapturing = false)
                            onError(t.message ?: "Capture failed")
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    mainHandler.post {
                        _uiState.value = _uiState.value.copy(isCapturing = false)
                        onError(exception.message ?: "Camera error")
                    }
                }
            }
        )
    }

    fun pauseCamera() {
        mainHandler.removeCallbacksAndMessages(null)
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
