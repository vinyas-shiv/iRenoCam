package com.vinyas.irenocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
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
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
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
  val parentLogicalId: String?,
  val isLogicalMultiCamera: Boolean,
  val focalMm: Float,
  val eq35mm: Float,
  val aperture: Float,
  val maxWidth: Int,
  val maxHeight: Int,
  val hasYuv: Boolean,
  val hasJpeg: Boolean,
  val hasHeic: Boolean,
  val roleTag: String
) {
  val shortSummary: String
    get() = "ID $cameraId · $roleTag (${String.format(Locale.US, "%.1fmm f/%.1f %dx%d", focalMm, aperture, maxWidth, maxHeight)})"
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
  val manualSensorOverrideId: String? = null,
  val manualStreamProfileOverride: StreamProfile? = null,
  val diagnosticReport: String = "Scanning Camera2 HAL..."
)

private enum class OpenStrategy {
  DIRECT_CAMERA_ID,
  LOGICAL_WITH_PHYSICAL_SUB_ID,
  LOGICAL_TELE_PARENT_ZOOM,
  LOGICAL_ZOOM_RATIO
}

private data class Camera2Route(
  val strategy: OpenStrategy,
  val parentCameraIdToOpen: String,
  val physicalSubId: String?,
  val effectiveSensorIdForSpecs: String,
  val requestZoomRatio: Float,
  val streamProfile: StreamProfile,
  val badge: String
)

class RenoCameraController(
  private val appContext: Context,
  val thermalGuardian: ThermalGuardian
) {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager

  private val cameraThread = HandlerThread("iRenoCam-Camera2").apply { start() }
  private val cameraHandler = Handler(cameraThread.looper)
  private val cameraExecutor = Executor { command -> cameraHandler.post(command) }

  private val saveExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
    Thread(r, "iRenoCam-GPU-Save").apply { priority = Thread.NORM_PRIORITY }
  }

  private var surfaceTexture: SurfaceTexture? = null
  var previewBitmapProvider: (() -> Bitmap?)? = null

  // Exclusively mutated on cameraHandler (event-driven actor waiting for onClosed before opening next sensor)
  private var cameraDevice: CameraDevice? = null
  private var captureSession: CameraCaptureSession? = null
  private var previewSurface: Surface? = null
  private var captureReader: ImageReader? = null
  private var activeReaderFormat: Int = ImageFormat.YUV_420_888
  private var previewRequestBuilder: CaptureRequest.Builder? = null
  private var isOpeningDevice: Boolean = false
  private var isClosingDevice: Boolean = false
  private var pendingReopenAfterClose: Boolean = false
  private var nextReopenDelayMs: Long = 45L
  private var shouldStayPaused: Boolean = false
  private var inUseRetryCount: Int = 0

  private val closeWatchdogRunnable = Runnable {
    if (isClosingDevice) {
      finishCloseAndMaybeReopenOnHandler("CloseWatchdog")
    }
  }

  private var activeOpenChars: CameraCharacteristics? = null
  private var activeSensorChars: CameraCharacteristics? = null
  private var activeRoute: Camera2Route? = null

  private var mainLogicalRearId: String = "0"
  private var dedicated1xRearId: String? = null
  private var frontSelfieId: String = "1"
  private var ultrawideSensorId: String? = null
  private var periscopeTeleSensorId: String? = null
  private var teleParentLogicalId: String? = null
  private var logicalMinZoom: Float = 1.0f
  private var logicalMaxZoom: Float = 20.0f
  private val parentLogicalByPhysId = mutableMapOf<String, String>()

  private val directOpenBlockedIds = mutableSetOf<String>()
  private val physicalStreamBlockedIds = mutableSetOf<String>()
  private val teleLogicalParentBlockedIds = mutableSetOf<String>()
  private val failedProfilesByRouteKey = mutableMapOf<String, MutableSet<StreamProfile>>()
  private var sensorsDiscovered = false
  private var lastSessionDiag: String = "Init"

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
      shouldStayPaused = false
      if (!sensorsDiscovered) discoverAllRenoSensors()
      requestReopenOnHandler()
    }
  }

  fun resumeIfSurfaceReady() {
    if (surfaceTexture != null) {
      cameraHandler.post {
        shouldStayPaused = false
        if (!sensorsDiscovered) discoverAllRenoSensors()
        if (cameraDevice == null && !isOpeningDevice) {
          requestReopenOnHandler()
        }
      }
    }
  }

  private fun discoverAllRenoSensors() {
    val map = PeriscopeHalSupport.discoverAllSensors(cameraManager)
    mainLogicalRearId = map.mainLogicalRearId
    dedicated1xRearId = map.dedicated1xRearId
    frontSelfieId = map.frontSelfieId
    ultrawideSensorId = map.ultrawideSensorId
    periscopeTeleSensorId = map.periscopeTeleSensorId
    teleParentLogicalId = map.teleParentLogicalId
    logicalMinZoom = map.logicalMinZoom
    logicalMaxZoom = map.logicalMaxZoom
    parentLogicalByPhysId.clear()
    parentLogicalByPhysId.putAll(map.parentLogicalByPhysId)
    sensorsDiscovered = true

    val diag = PeriscopeHalSupport.buildDiagnosticSummary(
      context = appContext,
      listedIds = map.listedIds,
      periscopeId = periscopeTeleSensorId,
      teleParentId = teleParentLogicalId,
      ultrawideId = ultrawideSensorId,
      minZoom = logicalMinZoom,
      maxZoom = logicalMaxZoom,
      sessionDiag = lastSessionDiag,
      sensors = map.taggedSensors
    )

    mainHandler.post {
      _uiState.value = _uiState.value.copy(
        hasUltrawide = map.hasUltrawide,
        minZoomRatio = if (map.hasUltrawide) 0.6f else 1.0f,
        maxZoomRatio = logicalMaxZoom.coerceAtLeast(15f),
        discoveredSensors = map.taggedSensors,
        diagnosticReport = diag
      )
    }
  }

  private fun routeKey(strategy: OpenStrategy, openId: String, physId: String?): String =
    "${strategy.name}:$openId:${physId ?: "-"}"

  private fun pickNextStreamProfile(
    strategy: OpenStrategy,
    openId: String,
    physId: String?,
    isAuxiliarySensor: Boolean,
    forcedProfile: StreamProfile?
  ): StreamProfile? {
    val failed = failedProfilesByRouteKey[routeKey(strategy, openId, physId)].orEmpty()
    if (forcedProfile != null && !failed.contains(forcedProfile)) return forcedProfile
    val order = if (isAuxiliarySensor) {
      listOf(
        StreamProfile.YUV_FULL_BINNED,
        StreamProfile.HEIC_FULL_BINNED,
        StreamProfile.YUV_MEDIUM_RES,
        StreamProfile.JPEG_STANDARD,
        StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
      )
    } else {
      listOf(
        StreamProfile.JPEG_STANDARD,
        StreamProfile.YUV_FULL_BINNED,
        StreamProfile.HEIC_FULL_BINNED,
        StreamProfile.YUV_MEDIUM_RES,
        StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
      )
    }
    return order.firstOrNull { !failed.contains(it) }
  }

  private fun computeRoute(state: CameraUiState): Camera2Route {
    val forcedProf = state.manualStreamProfileOverride

    state.manualSensorOverrideId?.let { forcedId ->
      val isAux = forcedId != mainLogicalRearId && forcedId != frontSelfieId
      val defaultReqZoom = if (forcedId == teleParentLogicalId) 3.10f else 1.0f
      if (!directOpenBlockedIds.contains(forcedId)) {
        val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, forcedId, null, isAux, forcedProf)
        if (prof != null) {
          return Camera2Route(
            strategy = OpenStrategy.DIRECT_CAMERA_ID,
            parentCameraIdToOpen = forcedId,
            physicalSubId = null,
            effectiveSensorIdForSpecs = forcedId,
            requestZoomRatio = defaultReqZoom,
            streamProfile = prof,
            badge = "Direct #$forcedId (${prof.shortLabel})"
          )
        }
      }
      val parentId = parentLogicalByPhysId[forcedId] ?: teleParentLogicalId ?: mainLogicalRearId
      if (parentId != forcedId && !physicalStreamBlockedIds.contains(forcedId)) {
        val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID, parentId, forcedId, true, forcedProf)
        if (prof != null) {
          return Camera2Route(
            strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
            parentCameraIdToOpen = parentId,
            physicalSubId = forcedId,
            effectiveSensorIdForSpecs = forcedId,
            requestZoomRatio = 1.0f,
            streamProfile = prof,
            badge = "Phys #$forcedId/#$parentId (${prof.shortLabel})"
          )
        }
      }
    }

    if (state.isFrontCamera) {
      val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, frontSelfieId, null, false, forcedProf)
        ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
      return Camera2Route(
        strategy = OpenStrategy.DIRECT_CAMERA_ID,
        parentCameraIdToOpen = frontSelfieId,
        physicalSubId = null,
        effectiveSensorIdForSpecs = frontSelfieId,
        requestZoomRatio = 1.0f,
        streamProfile = prof,
        badge = "IMX709 Front"
      )
    }

    return when (state.activeLens) {
      RenoLensStop.ULTRAWIDE -> {
        val uwId = ultrawideSensorId
        if (uwId != null && !directOpenBlockedIds.contains(uwId)) {
          val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, uwId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.DIRECT_CAMERA_ID,
              parentCameraIdToOpen = uwId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = uwId,
              requestZoomRatio = 1.0f,
              streamProfile = prof,
              badge = "IMX355 #$uwId (${prof.shortLabel})"
            )
          }
        }
        if (uwId != null && !physicalStreamBlockedIds.contains(uwId)) {
          val parentId = parentLogicalByPhysId[uwId] ?: mainLogicalRearId
          val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID, parentId, uwId, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
              parentCameraIdToOpen = parentId,
              physicalSubId = uwId,
              effectiveSensorIdForSpecs = uwId,
              requestZoomRatio = 1.0f,
              streamProfile = prof,
              badge = "IMX355 Phys #$uwId"
            )
          }
        }
        val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_ZOOM_RATIO, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = logicalMinZoom.coerceAtMost(1.0f),
          streamProfile = prof,
          badge = "Logical ${String.format(Locale.US, "%.1fx", logicalMinZoom)}"
        )
      }

      RenoLensStop.MAIN_1X -> {
        val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.DIRECT_CAMERA_ID,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = 1.0f,
          streamProfile = prof,
          badge = "IMX890 #$mainLogicalRearId"
        )
      }

      RenoLensStop.PORTRAIT_2X -> {
        val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.DIRECT_CAMERA_ID,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = 2.0f,
          streamProfile = prof,
          badge = "IMX890 #$mainLogicalRearId 2x"
        )
      }

      RenoLensStop.PERISCOPE_3X, RenoLensStop.PERISCOPE_6X -> {
        val teleId = periscopeTeleSensorId
        val teleParentId = teleParentLogicalId ?: teleId?.let { parentLogicalByPhysId[it] }
        val directCrop = if (state.activeLens == RenoLensStop.PERISCOPE_6X) 2.0f else 1.0f
        // On ID 5 (Wide 5.59mm + OV64B 13.30mm), optical FOV ratio is ~3.045x, so 3.10f crosses cleanly into OV64B!
        val teleClusterZoom = if (state.activeLens == RenoLensStop.PERISCOPE_6X) 6.0f else 3.10f
        val fallbackZoom = if (state.activeLens == RenoLensStop.PERISCOPE_6X) 6.0f else 3.0f

        // Stage 1: Direct openCamera("4") on physical 13.30mm f/2.50 OV64B Periscope (list=Y!)
        if (teleId != null && !directOpenBlockedIds.contains(teleId)) {
          val prof = pickNextStreamProfile(OpenStrategy.DIRECT_CAMERA_ID, teleId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.DIRECT_CAMERA_ID,
              parentCameraIdToOpen = teleId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = teleId,
              requestZoomRatio = directCrop,
              streamProfile = prof,
              badge = "OV64B #$teleId (${prof.shortLabel})"
            )
          }
        }

        // Stage 2: Parent Logical Wide+Periscope ID 5 + OutputConfiguration.setPhysicalCameraId("4")
        if (teleId != null && !physicalStreamBlockedIds.contains(teleId)) {
          val parentId = teleParentId ?: mainLogicalRearId
          val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID, parentId, teleId, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
              parentCameraIdToOpen = parentId,
              physicalSubId = teleId,
              effectiveSensorIdForSpecs = teleId,
              requestZoomRatio = directCrop,
              streamProfile = prof,
              badge = "OV64B Phys #$teleId/#$parentId (${prof.shortLabel})"
            )
          }
        }

        // Stage 3: Oppo's dedicated Logical Wide+Periscope cluster (ID 5!) at CONTROL_ZOOM_RATIO = 3.10f / 6.0f
        if (teleParentId != null &&
          teleParentId != mainLogicalRearId &&
          !teleLogicalParentBlockedIds.contains(teleParentId)
        ) {
          val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_TELE_PARENT_ZOOM, teleParentId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.LOGICAL_TELE_PARENT_ZOOM,
              parentCameraIdToOpen = teleParentId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = teleId ?: teleParentId,
              requestZoomRatio = teleClusterZoom,
              streamProfile = prof,
              badge = "TeleCluster #$teleParentId (${prof.shortLabel})"
            )
          }
        }

        // Stage 4: Main Logical Camera 0 fallback (only if ID 4 and ID 5 both fail every strategy)
        val prof = pickNextStreamProfile(OpenStrategy.LOGICAL_ZOOM_RATIO, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = fallbackZoom,
          streamProfile = prof,
          badge = "Fallback #0 ${fallbackZoom.toInt()}x"
        )
      }
    }
  }

  /**
   * Non-blocking Camera2 state machine:
   * Never calls openCamera(nextId) until the previous CameraDevice's StateCallback.onClosed() has fired,
   * preventing Snapdragon 8+ Gen 1 Dual-IFE MAX_CAMERAS_IN_USE / CAMERA_IN_USE collisions!
   */
  private fun requestReopenOnHandler(delayAfterCloseMs: Long = 45L) {
    if (shouldStayPaused || surfaceTexture == null) return

    if (isClosingDevice) {
      pendingReopenAfterClose = true
      nextReopenDelayMs = maxOf(nextReopenDelayMs, delayAfterCloseMs)
      return
    }

    if (isOpeningDevice) {
      pendingReopenAfterClose = true
      nextReopenDelayMs = maxOf(nextReopenDelayMs, delayAfterCloseMs)
      return
    }

    if (cameraDevice != null || captureSession != null) {
      pendingReopenAfterClose = true
      nextReopenDelayMs = delayAfterCloseMs
      beginAsyncCloseOnHandler()
      return
    }

    openSelectedRouteNowOnHandler()
  }

  private fun beginAsyncCloseOnHandler() {
    if (isClosingDevice) return

    val sess = captureSession
    val dev = cameraDevice
    captureSession = null
    cameraDevice = null
    previewRequestBuilder = null

    runCatching { sess?.stopRepeating() }
    runCatching { sess?.abortCaptures() }
    runCatching { sess?.close() }

    if (dev != null) {
      isClosingDevice = true
      cameraHandler.removeCallbacks(closeWatchdogRunnable)
      cameraHandler.postDelayed(closeWatchdogRunnable, 750L)
      runCatching { dev.close() }.onFailure {
        finishCloseAndMaybeReopenOnHandler("CloseThrow")
      }
    } else {
      releaseSurfacesOnHandler()
      if (pendingReopenAfterClose && !shouldStayPaused) {
        val waitMs = nextReopenDelayMs
        pendingReopenAfterClose = false
        nextReopenDelayMs = 45L
        cameraHandler.postDelayed({ requestReopenOnHandler() }, waitMs)
      }
    }
  }

  private fun finishCloseAndMaybeReopenOnHandler(source: String) {
    cameraHandler.removeCallbacks(closeWatchdogRunnable)
    isClosingDevice = false
    releaseSurfacesOnHandler()

    if (pendingReopenAfterClose && !shouldStayPaused) {
      val waitMs = nextReopenDelayMs
      pendingReopenAfterClose = false
      nextReopenDelayMs = 45L
      cameraHandler.postDelayed({ requestReopenOnHandler() }, waitMs)
    }
  }

  private fun releaseSurfacesOnHandler() {
    runCatching { previewSurface?.release() }
    previewSurface = null
    runCatching { captureReader?.close() }
    captureReader = null
  }

  @Suppress("MissingPermission")
  private fun openSelectedRouteNowOnHandler() {
    val st = surfaceTexture ?: return
    if (shouldStayPaused) return
    releaseSurfacesOnHandler()

    val state = _uiState.value
    val route = computeRoute(state)

    val openChars = runCatching { cameraManager.getCameraCharacteristics(route.parentCameraIdToOpen) }.getOrNull()
    val specChars = runCatching { cameraManager.getCameraCharacteristics(route.effectiveSensorIdForSpecs) }.getOrNull() ?: openChars

    if (openChars == null || specChars == null) {
      handleOpenDeviceFailureOnHandler(route, "NullChars", isBusyError = false)
      return
    }

    val is169 = state.aspect == CaptureAspect.RATIO_16_9
    val readerPair = PeriscopeHalSupport.chooseReaderForProfile(specChars, openChars, is169, route.streamProfile)
    if (route.streamProfile != StreamProfile.SINGLE_STREAM_PREVIEW_ONLY && readerPair == null) {
      handleSessionConfigFailureOnHandler(route, "FormatUnavailable")
      return
    }

    activeOpenChars = openChars
    activeSensorChars = specChars
    activeRoute = route

    val previewMaxCap = if (route.streamProfile == StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) 3840 else 1920
    val previewSize = PeriscopeHalSupport.chooseOptimalPreviewSize(specChars, openChars, is169, previewMaxCap)

    st.setDefaultBufferSize(previewSize.width, previewSize.height)
    val pSurface = Surface(st)
    previewSurface = pSurface

    captureReader = readerPair?.first
    activeReaderFormat = readerPair?.second ?: ImageFormat.UNKNOWN

    val expRange = specChars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    val expStep = specChars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()
      ?.let { if (it <= 0f) 0.1667f else it } ?: 0.1667f
    val minEv = if (expRange != null) (expRange.lower * expStep).coerceAtLeast(-3f) else -2f
    val maxEv = if (expRange != null) (expRange.upper * expStep).coerceAtMost(3f) else 2f

    val capDesc = if (readerPair != null) "${readerPair.first.width}x${readerPair.first.height}" else "${previewSize.width}x${previewSize.height}"
    lastSessionDiag = "Opening ${route.badge} [$capDesc]"

    val labelSpec = when {
      state.manualSensorOverrideId != null -> "ID #${state.manualSensorOverrideId} · ${route.streamProfile.shortLabel} $capDesc"
      state.isFrontCamera -> "32MP · IMX709 Selfie"
      else -> "${state.activeLens.hardwareSpec} · ${route.badge}"
    }
    refreshUiDiagAndStatus(minEv, maxEv, labelSpec)

    isOpeningDevice = true
    val openedOnce = AtomicBoolean(false)

    try {
      cameraManager.openCamera(
        route.parentCameraIdToOpen,
        object : CameraDevice.StateCallback() {
          override fun onOpened(camera: CameraDevice) {
            openedOnce.set(true)
            isOpeningDevice = false
            inUseRetryCount = 0
            cameraDevice = camera

            if (shouldStayPaused || pendingReopenAfterClose) {
              beginAsyncCloseOnHandler()
              return
            }
            createCaptureSessionOnHandler(camera, route, pSurface, captureReader?.surface)
          }

          override fun onClosed(camera: CameraDevice) {
            if (cameraDevice === camera) cameraDevice = null
            finishCloseAndMaybeReopenOnHandler("onClosed")
          }

          override fun onDisconnected(camera: CameraDevice) {
            isOpeningDevice = false
            if (cameraDevice === camera) cameraDevice = null
            isClosingDevice = true
            cameraHandler.removeCallbacks(closeWatchdogRunnable)
            cameraHandler.postDelayed(closeWatchdogRunnable, 600L)
            runCatching { camera.close() }.onFailure {
              finishCloseAndMaybeReopenOnHandler("DiscCloseThrow")
            }
          }

          override fun onError(camera: CameraDevice, error: Int) {
            val wasOpened = openedOnce.get()
            isOpeningDevice = false
            if (cameraDevice === camera) cameraDevice = null

            val isBusy = (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) && !wasOpened
            if (wasOpened) {
              recordStreamProfileFailure(route, "PostOpenHalErr=$error")
            } else {
              recordOpenDeviceFailure(route, "OpenErr=$error", isBusyError = isBusy)
            }

            pendingReopenAfterClose = !shouldStayPaused
            nextReopenDelayMs = if (isBusy) (120L * inUseRetryCount.coerceAtLeast(1)) else 55L
            isClosingDevice = true
            cameraHandler.removeCallbacks(closeWatchdogRunnable)
            cameraHandler.postDelayed(closeWatchdogRunnable, 600L)
            runCatching { camera.close() }.onFailure {
              finishCloseAndMaybeReopenOnHandler("ErrCloseThrow")
            }
          }
        },
        cameraHandler
      )
    } catch (t: Throwable) {
      isOpeningDevice = false
      releaseSurfacesOnHandler()
      val isBusy = t is CameraAccessException &&
        (t.reason == CameraAccessException.CAMERA_IN_USE || t.reason == CameraAccessException.MAX_CAMERAS_IN_USE)
      val reasonStr = if (t is CameraAccessException) "AccessErr=${t.reason}" else t.javaClass.simpleName
      handleOpenDeviceFailureOnHandler(route, reasonStr, isBusyError = isBusy)
    }
  }

  private fun refreshUiDiagAndStatus(
    minEv: Float = _uiState.value.minEvStops,
    maxEv: Float = _uiState.value.maxEvStops,
    statusLabel: String = _uiState.value.statusNote
  ) {
    val listedIds = runCatching { cameraManager.cameraIdList.toList() }.getOrDefault(emptyList())
    val diag = PeriscopeHalSupport.buildDiagnosticSummary(
      context = appContext,
      listedIds = listedIds,
      periscopeId = periscopeTeleSensorId,
      teleParentId = teleParentLogicalId,
      ultrawideId = ultrawideSensorId,
      minZoom = logicalMinZoom,
      maxZoom = logicalMaxZoom,
      sessionDiag = lastSessionDiag,
      sensors = _uiState.value.discoveredSensors
    )
    mainHandler.post {
      _uiState.value = _uiState.value.copy(
        minEvStops = minEv,
        maxEvStops = maxEv,
        statusNote = statusLabel,
        diagnosticReport = diag
      )
    }
  }

  private fun recordOpenDeviceFailure(
    failedRoute: Camera2Route,
    reason: String,
    isBusyError: Boolean
  ) {
    if (isBusyError && inUseRetryCount < 6) {
      inUseRetryCount += 1
      lastSessionDiag = "BusyRetry#$inUseRetryCount(id=${failedRoute.parentCameraIdToOpen}:$reason)"
      refreshUiDiagAndStatus()
      return
    }
    inUseRetryCount = 0
    lastSessionDiag = "OpenFail(${failedRoute.badge}:$reason)"
    when (failedRoute.strategy) {
      OpenStrategy.DIRECT_CAMERA_ID -> {
        if (failedRoute.parentCameraIdToOpen != mainLogicalRearId &&
          failedRoute.parentCameraIdToOpen != frontSelfieId
        ) {
          directOpenBlockedIds.add(failedRoute.parentCameraIdToOpen)
        }
      }
      OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID -> {
        failedRoute.physicalSubId?.let { physicalStreamBlockedIds.add(it) }
      }
      OpenStrategy.LOGICAL_TELE_PARENT_ZOOM -> {
        teleLogicalParentBlockedIds.add(failedRoute.parentCameraIdToOpen)
      }
      OpenStrategy.LOGICAL_ZOOM_RATIO -> Unit
    }
    refreshUiDiagAndStatus()
  }

  private fun handleOpenDeviceFailureOnHandler(
    failedRoute: Camera2Route,
    reason: String,
    isBusyError: Boolean
  ) {
    recordOpenDeviceFailure(failedRoute, reason, isBusyError)
    if (failedRoute.strategy == OpenStrategy.LOGICAL_ZOOM_RATIO && !isBusyError) return
    val waitMs = if (isBusyError) (120L * inUseRetryCount.coerceAtLeast(1)) else 55L
    cameraHandler.postDelayed({ requestReopenOnHandler() }, waitMs)
  }

  private fun recordStreamProfileFailure(failedRoute: Camera2Route, reason: String) {
    lastSessionDiag = "CfgStep(${failedRoute.badge}:${failedRoute.streamProfile.name}:$reason)"
    val key = routeKey(failedRoute.strategy, failedRoute.parentCameraIdToOpen, failedRoute.physicalSubId)
    val set = failedProfilesByRouteKey.getOrPut(key) { mutableSetOf() }
    set.add(failedRoute.streamProfile)

    val isAux = failedRoute.effectiveSensorIdForSpecs != mainLogicalRearId &&
      failedRoute.effectiveSensorIdForSpecs != frontSelfieId
    val nextProf = pickNextStreamProfile(
      failedRoute.strategy,
      failedRoute.parentCameraIdToOpen,
      failedRoute.physicalSubId,
      isAux,
      _uiState.value.manualStreamProfileOverride
    )

    if (nextProf == null) {
      when (failedRoute.strategy) {
        OpenStrategy.DIRECT_CAMERA_ID -> {
          if (failedRoute.parentCameraIdToOpen != mainLogicalRearId &&
            failedRoute.parentCameraIdToOpen != frontSelfieId
          ) {
            directOpenBlockedIds.add(failedRoute.parentCameraIdToOpen)
          }
        }
        OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID -> {
          failedRoute.physicalSubId?.let { physicalStreamBlockedIds.add(it) }
        }
        OpenStrategy.LOGICAL_TELE_PARENT_ZOOM -> {
          teleLogicalParentBlockedIds.add(failedRoute.parentCameraIdToOpen)
        }
        OpenStrategy.LOGICAL_ZOOM_RATIO -> Unit
      }
    }
    refreshUiDiagAndStatus()
  }

  private fun handleSessionConfigFailureOnHandler(failedRoute: Camera2Route, reason: String) {
    recordStreamProfileFailure(failedRoute, reason)
    requestReopenOnHandler(delayAfterCloseMs = 55L)
  }

  private fun createCaptureSessionOnHandler(
    camera: CameraDevice,
    route: Camera2Route,
    pSurface: Surface,
    rSurface: Surface?
  ) {
    try {
      val outputs = mutableListOf<OutputConfiguration>()
      val outPreview = OutputConfiguration(pSurface)
      if (route.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID && route.physicalSubId != null) {
        outPreview.setPhysicalCameraId(route.physicalSubId)
      }
      outputs.add(outPreview)

      if (rSurface != null) {
        val outCapture = OutputConfiguration(rSurface)
        if (route.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID && route.physicalSubId != null) {
          outCapture.setPhysicalCameraId(route.physicalSubId)
        }
        outputs.add(outCapture)
      }

      val sessionConfig = SessionConfiguration(
        SessionConfiguration.SESSION_REGULAR,
        outputs,
        cameraExecutor,
        object : CameraCaptureSession.StateCallback() {
          override fun onConfigured(session: CameraCaptureSession) {
            if (cameraDevice !== camera) return
            captureSession = session
            val builder = runCatching {
              camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(pSurface) }
            }.getOrNull() ?: return
            previewRequestBuilder = builder
            apply3AAndZoomToBuilder(builder, isStillCapture = false)

            val firstFrameDelivered = AtomicBoolean(false)
            val telemetryLogged = AtomicBoolean(false)
            var consecutiveFailures = 0

            val previewCallback = object : CameraCaptureSession.CaptureCallback() {
              override fun onCaptureCompleted(
                s: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
              ) {
                firstFrameDelivered.set(true)
                if (telemetryLogged.compareAndSet(false, true)) {
                  val liveFocal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
                  val activePhys = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) }.getOrNull()
                  } else {
                    null
                  }
                  val fStr = if (liveFocal != null) String.format(Locale.US, "%.2fmm", liveFocal) else "?"
                  lastSessionDiag = "OPEN ${route.badge} [${route.streamProfile.name}] liveFocal=$fStr phys=${activePhys ?: route.effectiveSensorIdForSpecs}"
                  refreshUiDiagAndStatus()
                }
              }

              override fun onCaptureFailed(
                s: CameraCaptureSession,
                request: CaptureRequest,
                failure: CaptureFailure
              ) {
                if (!firstFrameDelivered.get()) {
                  consecutiveFailures += 1
                  if (consecutiveFailures >= 8 &&
                    captureSession === session &&
                    route.streamProfile != StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
                  ) {
                    handleSessionConfigFailureOnHandler(route, "PreviewReqFail")
                  }
                }
              }
            }

            runCatching {
              session.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
            }

            val isAuxSensor = route.effectiveSensorIdForSpecs != mainLogicalRearId &&
              route.effectiveSensorIdForSpecs != frontSelfieId
            if (isAuxSensor && route.streamProfile != StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) {
              cameraHandler.postDelayed({
                if (captureSession === session && activeRoute === route && !firstFrameDelivered.get()) {
                  handleSessionConfigFailureOnHandler(route, "FrameStallWatchdog")
                }
              }, 1450L)
            }

            lastSessionDiag = "OPEN ${route.badge} [${route.streamProfile.name}]"
            val listedIds = runCatching { cameraManager.cameraIdList.toList() }.getOrDefault(emptyList())
            val diag = PeriscopeHalSupport.buildDiagnosticSummary(
              context = appContext,
              listedIds = listedIds,
              periscopeId = periscopeTeleSensorId,
              teleParentId = teleParentLogicalId,
              ultrawideId = ultrawideSensorId,
              minZoom = logicalMinZoom,
              maxZoom = logicalMaxZoom,
              sessionDiag = lastSessionDiag,
              sensors = _uiState.value.discoveredSensors
            )
            mainHandler.post {
              _uiState.value = _uiState.value.copy(isReady = true, diagnosticReport = diag)
            }
          }

          override fun onConfigureFailed(session: CameraCaptureSession) {
            handleSessionConfigFailureOnHandler(route, "onConfigureFailed")
          }
        }
      )
      camera.createCaptureSession(sessionConfig)
    } catch (t: Throwable) {
      handleSessionConfigFailureOnHandler(route, t.javaClass.simpleName)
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
    if (desiredAf != null) builder.set(CaptureRequest.CONTROL_AF_MODE, desiredAf)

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
        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
        builder.set(
          CaptureRequest.FLASH_MODE,
          if (isStillCapture) CameraMetadata.FLASH_MODE_SINGLE else CameraMetadata.FLASH_MODE_OFF
        )
      }
    }

    if (!isStillCapture) {
      val fpsRanges = openChars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
      val variableRange = fpsRanges
        ?.filter { it.upper == 30 && it.lower <= 15 }
        ?.minByOrNull { it.lower }
      if (variableRange != null) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, variableRange)
    }

    val expRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    val expStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.1667f
    if (expRange != null && expStep > 0f) {
      val idx = if (state.isAutoExposure) 0 else (state.evStops / expStep).roundToInt().coerceIn(expRange.lower, expRange.upper)
      builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
    }

    val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    if (maxAf > 0 && activeAfRegions != null) builder.set(CaptureRequest.CONTROL_AF_REGIONS, activeAfRegions)
    val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    if (maxAe > 0 && activeAeRegions != null) builder.set(CaptureRequest.CONTROL_AE_REGIONS, activeAeRegions)

    val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
    if (oisModes != null && oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
      builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
    }

    val zFactor = route.requestZoomRatio.coerceAtLeast(0.5f)
    var appliedZoomRatio = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && route.strategy != OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID) {
      val zRange = openChars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
      if (zRange != null && (zRange.upper > 1.05f || zRange.lower < 0.95f)) {
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zFactor.coerceIn(zRange.lower, zRange.upper))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
          runCatching {
            builder.set(CaptureRequest.CONTROL_SETTINGS_OVERRIDE, CameraMetadata.CONTROL_SETTINGS_OVERRIDE_ZOOM)
          }
        }
        appliedZoomRatio = true
      }
    }
    if (!appliedZoomRatio && zFactor > 1.01f) {
      val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
      if (activeArray != null && activeArray.width() > 64 && activeArray.height() > 64) {
        val maxDig = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 8f).coerceAtLeast(1f)
        val effZ = zFactor.coerceIn(1f, maxDig)
        val cropW = (activeArray.width() / effZ).toInt().coerceAtLeast(64)
        val cropH = (activeArray.height() / effZ).toInt().coerceAtLeast(64)
        val left = activeArray.left + (activeArray.width() - cropW) / 2
        val top = activeArray.top + (activeArray.height() - cropH) / 2
        builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
      }
    }

    if (isStillCapture && activeReaderFormat == ImageFormat.JPEG) {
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
      runCatching { session.setRepeatingRequest(builder.build(), null, cameraHandler) }
    }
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
      inUseRetryCount = 0
      val nextRoute = computeRoute(nextState)
      val curRoute = activeRoute
      val sameOpenSession = cameraDevice != null &&
        captureSession != null &&
        !isClosingDevice &&
        !isOpeningDevice &&
        curRoute != null &&
        curRoute.strategy == nextRoute.strategy &&
        curRoute.parentCameraIdToOpen == nextRoute.parentCameraIdToOpen &&
        curRoute.physicalSubId == nextRoute.physicalSubId &&
        curRoute.streamProfile == nextRoute.streamProfile

      if (sameOpenSession) {
        activeRoute = nextRoute
        mainHandler.post {
          _uiState.value = _uiState.value.copy(statusNote = "${stop.hardwareSpec} · ${nextRoute.badge}")
        }
        updateRepeatingPreview()
      } else {
        requestReopenOnHandler()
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
      directOpenBlockedIds.remove(sensor.cameraId)
      physicalStreamBlockedIds.remove(sensor.cameraId)
      teleLogicalParentBlockedIds.remove(sensor.cameraId)
      failedProfilesByRouteKey.keys
        .filter { it.contains(":${sensor.cameraId}:") || it.endsWith(":${sensor.cameraId}") }
        .toList()
        .forEach { failedProfilesByRouteKey.remove(it) }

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
    cameraHandler.post {
      inUseRetryCount = 0
      requestReopenOnHandler()
    }
  }

  fun selectStreamProfileOverride(profile: StreamProfile?) {
    cameraHandler.post {
      failedProfilesByRouteKey.clear()
      directOpenBlockedIds.clear()
      physicalStreamBlockedIds.clear()
      teleLogicalParentBlockedIds.clear()
      inUseRetryCount = 0
      mainHandler.post {
        _uiState.value = _uiState.value.copy(manualStreamProfileOverride = profile)
      }
      _uiState.value = _uiState.value.copy(manualStreamProfileOverride = profile)
      requestReopenOnHandler()
    }
  }

  fun setPinchZoom(zoomFactor: Float) {
    val state = _uiState.value
    if (state.isFrontCamera) return
    val route = activeRoute ?: return

    val isPurePhysicalStream = route.strategy == OpenStrategy.DIRECT_CAMERA_ID ||
      route.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID
    val baseOptical = when {
      state.manualSensorOverrideId != null -> 1.0f
      isPurePhysicalStream &&
        (state.activeLens == RenoLensStop.PERISCOPE_3X || state.activeLens == RenoLensStop.PERISCOPE_6X) -> 3.0f
      isPurePhysicalStream && state.activeLens == RenoLensStop.ULTRAWIDE -> 0.6f
      else -> 1.0f
    }

    val nextUiZoom = (state.currentZoomRatio * zoomFactor).coerceIn(state.minZoomRatio, 18.0f)

    if (state.manualSensorOverrideId == null && periscopeTeleSensorId != null) {
      if (state.currentZoomRatio < 2.95f && nextUiZoom >= 3.0f) {
        selectLens(RenoLensStop.PERISCOPE_3X)
        return
      } else if (state.currentZoomRatio >= 2.95f && nextUiZoom < 2.85f) {
        selectLens(RenoLensStop.PORTRAIT_2X)
        return
      }
    }

    val minAllowedReq = if (isPurePhysicalStream) 1.0f else logicalMinZoom
    val reqZ = (nextUiZoom / baseOptical).coerceIn(minAllowedReq, 12.0f)
    activeRoute = route.copy(requestZoomRatio = reqZ)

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
    cameraHandler.post {
      inUseRetryCount = 0
      requestReopenOnHandler()
    }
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
      cameraHandler.post { requestReopenOnHandler() }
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
          triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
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

    if (activeRoute?.streamProfile == StreamProfile.SINGLE_STREAM_PREVIEW_ONLY || captureReader == null) {
      val previewBmp = previewBitmapProvider?.invoke()
      if (previewBmp == null) {
        _uiState.value = _uiState.value.copy(isCapturing = false)
        onError("Viewfinder frame not ready")
        return
      }
      saveExecutor.execute {
        val result = IphoneColorEngine.processAndSaveCapture(
          context = appContext,
          jpegBytes = null,
          fallbackRawBitmap = previewBmp,
          rotationDegrees = 0,
          mirrorHorizontal = false,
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
            onError("Could not save photo")
          }
        }
      }
      return
    }

    cameraHandler.post {
      val device = cameraDevice
      val session = captureSession
      val reader = captureReader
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
        val encodedBytes: ByteArray? = try {
          if (image.format == ImageFormat.YUV_420_888) {
            PeriscopeHalSupport.yuv420ToJpegBytes(image, 96)
          } else {
            val buf = image.planes[0].buffer
            buf.rewind()
            ByteArray(buf.remaining()).also { buf.get(it) }
          }
        } finally {
          runCatching { image.close() }
        }

        if (encodedBytes == null) {
          mainHandler.post {
            _uiState.value = _uiState.value.copy(isCapturing = false)
            onError("Frame decode error")
          }
          return@setOnImageAvailableListener
        }

        saveExecutor.execute {
          try {
            val rotation = PeriscopeHalSupport.resolveExifOrSensorRotation(encodedBytes, sensorOrientation)
            val result = IphoneColorEngine.processAndSaveCapture(
              context = appContext,
              jpegBytes = encodedBytes,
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
          if (activeRoute?.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID) {
            previewSurface?.let { addTarget(it) }
          }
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

  fun pauseCamera() {
    mainHandler.removeCallbacksAndMessages(null)
    cameraHandler.removeCallbacks(clearFocusRunnable)
    cameraHandler.post {
      shouldStayPaused = true
      pendingReopenAfterClose = false
      beginAsyncCloseOnHandler()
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
    cameraHandler.postDelayed({
      runCatching { cameraThread.quitSafely() }
    }, 350L)
    saveExecutor.shutdown()
  }
}
