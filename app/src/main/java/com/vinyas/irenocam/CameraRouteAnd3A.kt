package com.vinyas.irenocam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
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
  MAIN_1X("1x", 1.0f, "24mm · IMX890"),
  PORTRAIT_2X("2x", 2.0f, "48mm · 2x Crop"),
  PERISCOPE_3X("3x", 3.0f, "71mm · OV64B"),
  PERISCOPE_6X("6x", 6.0f, "142mm · OV64B")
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
    get() = "#$cameraId $roleTag (${String.format(Locale.US, "%.1fmm f/%.1f", focalMm, aperture)})"
}

data class CameraUiState(
  val isReady: Boolean = false,
  val isSwitchingHardware: Boolean = false,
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
  val statusNote: String = "24mm · IMX890",
  val discoveredSensors: List<DiscoveredSensorInfo> = emptyList(),
  val manualSensorOverrideId: String? = null,
  val manualStreamProfileOverride: StreamProfile? = null,
  val diagnosticReport: String = "Scanning Camera2 HAL..."
)

internal enum class OpenStrategy {
  DIRECT_CAMERA_ID,
  LOGICAL_WITH_PHYSICAL_SUB_ID,
  LOGICAL_TELE_PARENT_ZOOM,
  LOGICAL_ZOOM_RATIO
}

internal data class Camera2Route(
  val strategy: OpenStrategy,
  val parentCameraIdToOpen: String,
  val physicalSubId: String?,
  val effectiveSensorIdForSpecs: String,
  val requestZoomRatio: Float,
  val streamProfile: StreamProfile,
  val badge: String
)

internal object CameraRouteAnd3A {

  fun routeKey(strategy: OpenStrategy, openId: String, physId: String?): String =
    "${strategy.name}:$openId:${physId ?: "-"}"

  fun pickNextStreamProfile(
    failedProfilesByRouteKey: Map<String, Set<StreamProfile>>,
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

  fun computeRoute(
    state: CameraUiState,
    mainLogicalRearId: String,
    frontSelfieId: String,
    ultrawideSensorId: String?,
    periscopeTeleSensorId: String?,
    teleParentLogicalId: String?,
    logicalMinZoom: Float,
    parentLogicalByPhysId: Map<String, String>,
    directOpenBlockedIds: Set<String>,
    physicalStreamBlockedIds: Set<String>,
    teleLogicalParentBlockedIds: Set<String>,
    failedProfilesByRouteKey: Map<String, Set<StreamProfile>>
  ): Camera2Route {
    val forcedProf = state.manualStreamProfileOverride

    state.manualSensorOverrideId?.let { forcedId ->
      val isAux = forcedId != mainLogicalRearId && forcedId != frontSelfieId
      val defaultReqZoom = if (forcedId == teleParentLogicalId) 3.10f else 1.0f
      if (!directOpenBlockedIds.contains(forcedId)) {
        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, forcedId, null, isAux, forcedProf)
        if (prof != null) {
          return Camera2Route(
            strategy = OpenStrategy.DIRECT_CAMERA_ID,
            parentCameraIdToOpen = forcedId,
            physicalSubId = null,
            effectiveSensorIdForSpecs = forcedId,
            requestZoomRatio = defaultReqZoom,
            streamProfile = prof,
            badge = "ID #$forcedId"
          )
        }
      }
      val parentId = parentLogicalByPhysId[forcedId] ?: teleParentLogicalId ?: mainLogicalRearId
      if (parentId != forcedId && !physicalStreamBlockedIds.contains(forcedId)) {
        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID, parentId, forcedId, true, forcedProf)
        if (prof != null) {
          return Camera2Route(
            strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
            parentCameraIdToOpen = parentId,
            physicalSubId = forcedId,
            effectiveSensorIdForSpecs = forcedId,
            requestZoomRatio = 1.0f,
            streamProfile = prof,
            badge = "Phys #$forcedId"
          )
        }
      }
    }

    if (state.isFrontCamera) {
      val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, frontSelfieId, null, false, forcedProf)
        ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
      return Camera2Route(
        strategy = OpenStrategy.DIRECT_CAMERA_ID,
        parentCameraIdToOpen = frontSelfieId,
        physicalSubId = null,
        effectiveSensorIdForSpecs = frontSelfieId,
        requestZoomRatio = 1.0f,
        streamProfile = prof,
        badge = "32MP · IMX709"
      )
    }

    return when (state.activeLens) {
      RenoLensStop.ULTRAWIDE -> {
        // FAST PATH: On Oppo Reno 10 Pro+, ID 0 fuses [ID 3 Ultrawide + ID 2 Wide] with zoom=0.60..10.0!
        // Routing 0.6x, 1x, and 2x through the SAME open ID 0 session makes 0.6x <-> 1x <-> 2x 0ms instant!
        if (logicalMinZoom <= 0.85f) {
          val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, mainLogicalRearId, null, false, forcedProf)
            ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
          return Camera2Route(
            strategy = OpenStrategy.DIRECT_CAMERA_ID,
            parentCameraIdToOpen = mainLogicalRearId,
            physicalSubId = null,
            effectiveSensorIdForSpecs = mainLogicalRearId,
            requestZoomRatio = logicalMinZoom.coerceAtMost(0.62f),
            streamProfile = prof,
            badge = "16mm · IMX355"
          )
        }
        val uwId = ultrawideSensorId
        if (uwId != null && !directOpenBlockedIds.contains(uwId)) {
          val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, uwId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.DIRECT_CAMERA_ID,
              parentCameraIdToOpen = uwId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = uwId,
              requestZoomRatio = 1.0f,
              streamProfile = prof,
              badge = "16mm · IMX355"
            )
          }
        }
        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.LOGICAL_ZOOM_RATIO, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = logicalMinZoom.coerceAtMost(1.0f),
          streamProfile = prof,
          badge = "16mm · IMX355"
        )
      }

      RenoLensStop.MAIN_1X -> {
        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.DIRECT_CAMERA_ID,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = 1.0f,
          streamProfile = prof,
          badge = "24mm · IMX890"
        )
      }

      RenoLensStop.PORTRAIT_2X -> {
        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.DIRECT_CAMERA_ID,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = 2.0f,
          streamProfile = prof,
          badge = "48mm · 2x Crop"
        )
      }

      RenoLensStop.PERISCOPE_3X, RenoLensStop.PERISCOPE_6X -> {
        val teleId = periscopeTeleSensorId
        val teleParentId = teleParentLogicalId ?: teleId?.let { parentLogicalByPhysId[it] }
        val is6x = state.activeLens == RenoLensStop.PERISCOPE_6X
        val directCrop = if (is6x) 2.0f else 1.0f
        val teleClusterZoom = if (is6x) 6.0f else 3.10f
        val fallbackZoom = if (is6x) 6.0f else 3.0f
        val cleanBadge = if (is6x) "142mm · OV64B" else "71mm · OV64B"

        if (teleId != null && !directOpenBlockedIds.contains(teleId)) {
          val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.DIRECT_CAMERA_ID, teleId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.DIRECT_CAMERA_ID,
              parentCameraIdToOpen = teleId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = teleId,
              requestZoomRatio = directCrop,
              streamProfile = prof,
              badge = cleanBadge
            )
          }
        }

        if (teleId != null && !physicalStreamBlockedIds.contains(teleId)) {
          val parentId = teleParentId ?: mainLogicalRearId
          val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID, parentId, teleId, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID,
              parentCameraIdToOpen = parentId,
              physicalSubId = teleId,
              effectiveSensorIdForSpecs = teleId,
              requestZoomRatio = directCrop,
              streamProfile = prof,
              badge = cleanBadge
            )
          }
        }

        if (teleParentId != null &&
          teleParentId != mainLogicalRearId &&
          !teleLogicalParentBlockedIds.contains(teleParentId)
        ) {
          val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.LOGICAL_TELE_PARENT_ZOOM, teleParentId, null, true, forcedProf)
          if (prof != null) {
            return Camera2Route(
              strategy = OpenStrategy.LOGICAL_TELE_PARENT_ZOOM,
              parentCameraIdToOpen = teleParentId,
              physicalSubId = null,
              effectiveSensorIdForSpecs = teleId ?: teleParentId,
              requestZoomRatio = teleClusterZoom,
              streamProfile = prof,
              badge = cleanBadge
            )
          }
        }

        val prof = pickNextStreamProfile(failedProfilesByRouteKey, OpenStrategy.LOGICAL_ZOOM_RATIO, mainLogicalRearId, null, false, forcedProf)
          ?: StreamProfile.SINGLE_STREAM_PREVIEW_ONLY
        Camera2Route(
          strategy = OpenStrategy.LOGICAL_ZOOM_RATIO,
          parentCameraIdToOpen = mainLogicalRearId,
          physicalSubId = null,
          effectiveSensorIdForSpecs = mainLogicalRearId,
          requestZoomRatio = fallbackZoom,
          streamProfile = prof,
          badge = "${fallbackZoom.toInt()}x Digital"
        )
      }
    }
  }

  fun apply3AAndZoom(
    builder: CaptureRequest.Builder,
    state: CameraUiState,
    chars: CameraCharacteristics,
    openChars: CameraCharacteristics,
    route: Camera2Route,
    activeAfRegions: Array<MeteringRectangle>?,
    activeAeRegions: Array<MeteringRectangle>?,
    activeReaderFormat: Int,
    isStillCapture: Boolean
  ) {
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

  fun computeMeteringRegions(
    chars: CameraCharacteristics,
    isFront: Boolean,
    viewWidth: Int,
    viewHeight: Int,
    tapX: Float,
    tapY: Float
  ): Array<MeteringRectangle>? {
    val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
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
    return arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
  }
}
