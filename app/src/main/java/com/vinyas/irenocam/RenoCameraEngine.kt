package com.vinyas.irenocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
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
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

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

  private var cameraDevice: CameraDevice? = null
  private var captureSession: CameraCaptureSession? = null
  private var previewSurface: Surface? = null
  private var captureReader: ImageReader? = null
  private var activeReaderFormat: Int = ImageFormat.YUV_420_888
  private var previewRequestBuilder: CaptureRequest.Builder? = null
  private var isOpeningDevice: Boolean = false
  private var isClosingDevice: Boolean = false
  private var pendingReopenAfterClose: Boolean = false
  private var nextReopenDelayMs: Long = 0L
  private var shouldStayPaused: Boolean = false
  private var inUseRetryCount: Int = 0

  private val closeWatchdogRunnable = Runnable {
    if (isClosingDevice) finishCloseAndMaybeReopenOnHandler()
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
  private var cachedListedIds: List<String> = emptyList()
  private var cachedSpecsById: Map<String, CachedCameraSpecs> = emptyMap()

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
    cameraHandler.post {
      if (!sensorsDiscovered) discoverAllRenoSensors()
    }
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
      requestReopenOnHandler(0L)
    }
  }

  fun resumeIfSurfaceReady() {
    if (surfaceTexture != null) {
      cameraHandler.post {
        shouldStayPaused = false
        if (!sensorsDiscovered) discoverAllRenoSensors()
        if (cameraDevice == null && !isOpeningDevice) requestReopenOnHandler(0L)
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
    cachedListedIds = map.listedIds
    cachedSpecsById = map.specsById
    parentLogicalByPhysId.clear()
    parentLogicalByPhysId.putAll(map.parentLogicalByPhysId)
    sensorsDiscovered = true

    val diag = PeriscopeHalSupport.buildDiagnosticSummary(
      context = appContext,
      listedIds = cachedListedIds,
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

  private fun computeRoute(state: CameraUiState): Camera2Route =
    CameraRouteAnd3A.computeRoute(
      state = state,
      mainLogicalRearId = mainLogicalRearId,
      frontSelfieId = frontSelfieId,
      ultrawideSensorId = ultrawideSensorId,
      periscopeTeleSensorId = periscopeTeleSensorId,
      teleParentLogicalId = teleParentLogicalId,
      logicalMinZoom = logicalMinZoom,
      parentLogicalByPhysId = parentLogicalByPhysId,
      directOpenBlockedIds = directOpenBlockedIds,
      physicalStreamBlockedIds = physicalStreamBlockedIds,
      teleLogicalParentBlockedIds = teleLogicalParentBlockedIds,
      failedProfilesByRouteKey = failedProfilesByRouteKey
    )

  private fun requestReopenOnHandler(delayAfterCloseMs: Long = 0L) {
    if (shouldStayPaused || surfaceTexture == null) return

    if (isClosingDevice || isOpeningDevice) {
      pendingReopenAfterClose = true
      nextReopenDelayMs = maxOf(nextReopenDelayMs, delayAfterCloseMs)
      return
    }

    if (cameraDevice != null || captureSession != null) {
      pendingReopenAfterClose = true
      nextReopenDelayMs = delayAfterCloseMs
      mainHandler.post {
        _uiState.value = _uiState.value.copy(isSwitchingHardware = true)
      }
      beginAsyncCloseOnHandler()
      return
    }

    openSelectedRouteNowOnHandler()
  }

  private fun beginAsyncCloseOnHandler() {
    if (isClosingDevice) return

    val dev = cameraDevice
    captureSession = null
    cameraDevice = null
    previewRequestBuilder = null

    if (dev != null) {
      isClosingDevice = true
      cameraHandler.removeCallbacks(closeWatchdogRunnable)
      cameraHandler.postDelayed(closeWatchdogRunnable, 600L)
      runCatching { dev.close() }.onFailure { finishCloseAndMaybeReopenOnHandler() }
    } else {
      releaseSurfacesOnHandler()
      if (pendingReopenAfterClose && !shouldStayPaused) {
        val waitMs = nextReopenDelayMs
        pendingReopenAfterClose = false
        nextReopenDelayMs = 0L
        if (waitMs <= 0L) requestReopenOnHandler(0L)
        else cameraHandler.postDelayed({ requestReopenOnHandler(0L) }, waitMs)
      }
    }
  }

  private fun finishCloseAndMaybeReopenOnHandler() {
    cameraHandler.removeCallbacks(closeWatchdogRunnable)
    isClosingDevice = false
    releaseSurfacesOnHandler()

    if (pendingReopenAfterClose && !shouldStayPaused) {
      val waitMs = nextReopenDelayMs
      pendingReopenAfterClose = false
      nextReopenDelayMs = 0L
      if (waitMs <= 0L) requestReopenOnHandler(0L)
      else cameraHandler.postDelayed({ requestReopenOnHandler(0L) }, waitMs)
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

    val openCache = cachedSpecsById[route.parentCameraIdToOpen]
    val specCache = cachedSpecsById[route.effectiveSensorIdForSpecs] ?: openCache
    val openChars = openCache?.characteristics
      ?: runCatching { cameraManager.getCameraCharacteristics(route.parentCameraIdToOpen) }.getOrNull()
    val specChars = specCache?.characteristics
      ?: runCatching { cameraManager.getCameraCharacteristics(route.effectiveSensorIdForSpecs) }.getOrNull()
      ?: openChars

    if (openChars == null || specChars == null) {
      handleOpenDeviceFailureOnHandler(route, "NullChars", isBusyError = false)
      return
    }

    val is169 = state.aspect == CaptureAspect.RATIO_16_9
    val readerPair = PeriscopeHalSupport.chooseReaderFromCached(
      specCache, openCache, specChars, openChars, is169, route.streamProfile
    )
    if (route.streamProfile != StreamProfile.SINGLE_STREAM_PREVIEW_ONLY && readerPair == null) {
      handleSessionConfigFailureOnHandler(route, "FormatUnavailable")
      return
    }

    activeOpenChars = openChars
    activeSensorChars = specChars
    activeRoute = route

    val previewMaxCap = if (route.streamProfile == StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) 3840 else 1920
    val previewSize = PeriscopeHalSupport.choosePreviewSizeFromCached(
      specCache, openCache, specChars, openChars, is169, previewMaxCap
    )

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
    lastSessionDiag = "Opening #${route.parentCameraIdToOpen} ${route.badge} [$capDesc]"

    val labelSpec = when {
      state.manualSensorOverrideId != null -> "ID #${state.manualSensorOverrideId} · ${route.streamProfile.shortLabel}"
      else -> route.badge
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
            finishCloseAndMaybeReopenOnHandler()
          }

          override fun onDisconnected(camera: CameraDevice) {
            isOpeningDevice = false
            if (cameraDevice === camera) cameraDevice = null
            isClosingDevice = true
            cameraHandler.removeCallbacks(closeWatchdogRunnable)
            cameraHandler.postDelayed(closeWatchdogRunnable, 500L)
            runCatching { camera.close() }.onFailure { finishCloseAndMaybeReopenOnHandler() }
          }

          override fun onError(camera: CameraDevice, error: Int) {
            val wasOpened = openedOnce.get()
            isOpeningDevice = false
            if (cameraDevice === camera) cameraDevice = null

            val isBusy = (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) && !wasOpened
            if (wasOpened) recordStreamProfileFailure(route, "PostOpenHalErr=$error")
            else recordOpenDeviceFailure(route, "OpenErr=$error", isBusyError = isBusy)

            pendingReopenAfterClose = !shouldStayPaused
            nextReopenDelayMs = if (isBusy) (80L * inUseRetryCount.coerceAtLeast(1)) else 15L
            isClosingDevice = true
            cameraHandler.removeCallbacks(closeWatchdogRunnable)
            cameraHandler.postDelayed(closeWatchdogRunnable, 500L)
            runCatching { camera.close() }.onFailure { finishCloseAndMaybeReopenOnHandler() }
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
    val diag = PeriscopeHalSupport.buildDiagnosticSummary(
      context = appContext,
      listedIds = cachedListedIds,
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
    lastSessionDiag = "OpenFail(#${failedRoute.parentCameraIdToOpen}:$reason)"
    when (failedRoute.strategy) {
      OpenStrategy.DIRECT_CAMERA_ID -> {
        if (failedRoute.parentCameraIdToOpen != mainLogicalRearId &&
          failedRoute.parentCameraIdToOpen != frontSelfieId
        ) {
          directOpenBlockedIds.add(failedRoute.parentCameraIdToOpen)
        }
      }
      OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID -> failedRoute.physicalSubId?.let { physicalStreamBlockedIds.add(it) }
      OpenStrategy.LOGICAL_TELE_PARENT_ZOOM -> teleLogicalParentBlockedIds.add(failedRoute.parentCameraIdToOpen)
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
    val waitMs = if (isBusyError) (80L * inUseRetryCount.coerceAtLeast(1)) else 15L
    cameraHandler.postDelayed({ requestReopenOnHandler(0L) }, waitMs)
  }

  private fun recordStreamProfileFailure(failedRoute: Camera2Route, reason: String) {
    lastSessionDiag = "CfgStep(#${failedRoute.parentCameraIdToOpen}:${failedRoute.streamProfile.name}:$reason)"
    val key = CameraRouteAnd3A.routeKey(failedRoute.strategy, failedRoute.parentCameraIdToOpen, failedRoute.physicalSubId)
    val set = failedProfilesByRouteKey.getOrPut(key) { mutableSetOf() }
    set.add(failedRoute.streamProfile)

    val isAux = failedRoute.effectiveSensorIdForSpecs != mainLogicalRearId &&
      failedRoute.effectiveSensorIdForSpecs != frontSelfieId
    val nextProf = CameraRouteAnd3A.pickNextStreamProfile(
      failedProfilesByRouteKey,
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
        OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID -> failedRoute.physicalSubId?.let { physicalStreamBlockedIds.add(it) }
        OpenStrategy.LOGICAL_TELE_PARENT_ZOOM -> teleLogicalParentBlockedIds.add(failedRoute.parentCameraIdToOpen)
        OpenStrategy.LOGICAL_ZOOM_RATIO -> Unit
      }
    }
    refreshUiDiagAndStatus()
  }

  private fun handleSessionConfigFailureOnHandler(failedRoute: Camera2Route, reason: String) {
    recordStreamProfileFailure(failedRoute, reason)
    requestReopenOnHandler(delayAfterCloseMs = 15L)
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
                  lastSessionDiag = "OPEN #${route.parentCameraIdToOpen} [${route.streamProfile.name}] liveFocal=$fStr phys=${activePhys ?: route.effectiveSensorIdForSpecs}"
                  val diag = PeriscopeHalSupport.buildDiagnosticSummary(
                    context = appContext,
                    listedIds = cachedListedIds,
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
                      isReady = true,
                      isSwitchingHardware = false,
                      diagnosticReport = diag
                    )
                  }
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

            runCatching { session.setRepeatingRequest(builder.build(), previewCallback, cameraHandler) }

            val isAuxSensor = route.effectiveSensorIdForSpecs != mainLogicalRearId &&
              route.effectiveSensorIdForSpecs != frontSelfieId
            if (isAuxSensor && route.streamProfile != StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) {
              cameraHandler.postDelayed({
                if (captureSession === session && activeRoute === route && !firstFrameDelivered.get()) {
                  handleSessionConfigFailureOnHandler(route, "FrameStallWatchdog")
                }
              }, 1350L)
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

  private fun apply3AAndZoomToBuilder(builder: CaptureRequest.Builder, isStillCapture: Boolean) {
    val chars = activeSensorChars ?: activeOpenChars ?: return
    val openChars = activeOpenChars ?: chars
    val route = activeRoute ?: return
    CameraRouteAnd3A.apply3AAndZoom(
      builder = builder,
      state = _uiState.value,
      chars = chars,
      openChars = openChars,
      route = route,
      activeAfRegions = activeAfRegions,
      activeAeRegions = activeAeRegions,
      activeReaderFormat = activeReaderFormat,
      isStillCapture = isStillCapture
    )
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
      manualSensorOverrideId = null,
      statusNote = stop.hardwareSpec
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
          _uiState.value = _uiState.value.copy(
            isSwitchingHardware = false,
            statusNote = nextRoute.badge
          )
        }
        val session = captureSession
        val builder = previewRequestBuilder
        if (session != null && builder != null) {
          apply3AAndZoomToBuilder(builder, isStillCapture = false)
          runCatching { session.setRepeatingRequest(builder.build(), null, cameraHandler) }
        }
      } else {
        requestReopenOnHandler(0L)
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
        sensor.roleTag.contains("OV64B") || sensor.roleTag.contains("Tele") -> RenoLensStop.PERISCOPE_3X
        sensor.roleTag.contains("IMX355") -> RenoLensStop.ULTRAWIDE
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
      requestReopenOnHandler(0L)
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
      requestReopenOnHandler(0L)
    }
  }

  fun setPinchZoom(zoomFactor: Float) {
    val state = _uiState.value
    if (state.isFrontCamera) return
    val route = activeRoute ?: return

    val isPurePhysicalAux = (route.strategy == OpenStrategy.DIRECT_CAMERA_ID ||
      route.strategy == OpenStrategy.LOGICAL_WITH_PHYSICAL_SUB_ID) &&
      route.parentCameraIdToOpen != mainLogicalRearId

    val baseOptical = when {
      state.manualSensorOverrideId != null -> 1.0f
      isPurePhysicalAux &&
        (state.activeLens == RenoLensStop.PERISCOPE_3X || state.activeLens == RenoLensStop.PERISCOPE_6X) -> 3.0f
      isPurePhysicalAux && state.activeLens == RenoLensStop.ULTRAWIDE -> 0.6f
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

    val minAllowedReq = if (isPurePhysicalAux) 1.0f else logicalMinZoom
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
      statusNote = String.format(Locale.US, "%.1fx · %s", nextUiZoom, nearestStop.hardwareSpec.substringAfter("· "))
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
      requestReopenOnHandler(0L)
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
      cameraHandler.post { requestReopenOnHandler(0L) }
    }
  }

  fun toggleGrid() {
    _uiState.value = _uiState.value.copy(showGrid = !_uiState.value.showGrid)
  }

  fun tapToFocus(viewWidth: Int, viewHeight: Int, tapX: Float, tapY: Float) {
    if (viewWidth <= 0 || viewHeight <= 0) return
    cameraHandler.post {
      val chars = activeSensorChars ?: activeOpenChars ?: return@post
      val metering = CameraRouteAnd3A.computeMeteringRegions(
        chars = chars,
        isFront = _uiState.value.isFrontCamera,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        tapX = tapX,
        tapY = tapY
      ) ?: return@post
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
      isSwitchingHardware = false,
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
