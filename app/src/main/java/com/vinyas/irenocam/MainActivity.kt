package com.vinyas.irenocam

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.TextureView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal val IphoneYellow = Color(0xFFFFD60A)
internal val ObsidianBlack = Color(0xFF000000)
internal val PillSurface = Color(0xCC1C1C1E)
internal val DrawerSurface = Color(0xF0141416)
internal val ThermalGreen = Color(0xFF30D158)
internal val ThermalAmber = Color(0xFFFF9F0A)
internal val ThermalRed = Color(0xFFFF453A)

class MainActivity : ComponentActivity() {

  private lateinit var thermalGuardian: ThermalGuardian
  private lateinit var cameraController: RenoCameraController
  private var volumeShutterCallback: (() -> Unit)? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
    }
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
      hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    thermalGuardian = ThermalGuardian(applicationContext)
    cameraController = RenoCameraController(applicationContext, thermalGuardian)

    setContent {
      MaterialTheme(colorScheme = darkColorScheme(primary = IphoneYellow, background = ObsidianBlack)) {
        IRenoCamScreen(
          controller = cameraController,
          thermalGuardian = thermalGuardian,
          registerVolumeShutter = { cb -> volumeShutterCallback = cb }
        )
      }
    }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
      volumeShutterCallback?.invoke()
      return true
    }
    return super.onKeyDown(keyCode, event)
  }

  override fun onDestroy() {
    volumeShutterCallback = null
    cameraController.release()
    super.onDestroy()
  }
}

@Composable
private fun IRenoCamScreen(
  controller: RenoCameraController,
  thermalGuardian: ThermalGuardian,
  registerVolumeShutter: ((() -> Unit)?) -> Unit
) {
  val context = LocalContext.current
  val view = LocalView.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    )
  }

  val permLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    hasCameraPermission = granted
  }

  LaunchedEffect(Unit) {
    if (!hasCameraPermission) {
      permLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  if (!hasCameraPermission) {
    PermissionGateScreen(onRequest = { permLauncher.launch(Manifest.permission.CAMERA) })
    return
  }

  val prefs = remember { context.getSharedPreferences("irenocam_prefs", Context.MODE_PRIVATE) }
  var selectedStyle by remember {
    val savedName = prefs.getString("style", PhotographicStyle.STANDARD.name)
    val initial = runCatching { PhotographicStyle.valueOf(savedName!!) }
      .getOrDefault(PhotographicStyle.STANDARD)
    mutableStateOf(initial)
  }
  var toneOffset by remember { mutableFloatStateOf(prefs.getFloat("tone_offset", 0f)) }
  var warmthOffset by remember { mutableFloatStateOf(prefs.getFloat("warmth_offset", 0f)) }
  var showStylesTray by remember { mutableStateOf(false) }
  var showSensorDrawer by remember { mutableStateOf(false) }
  var showShutterBlink by remember { mutableStateOf(false) }
  var saveBannerToken by remember { mutableIntStateOf(0) }
  var showSaveBanner by remember { mutableStateOf(false) }

  val compareInteraction = remember { MutableInteractionSource() }
  val isComparingStock by compareInteraction.collectIsPressedAsState()

  val gradeParams = remember(selectedStyle, toneOffset, warmthOffset, isComparingStock) {
    ColorGradeParams(
      style = selectedStyle,
      toneOffset = toneOffset,
      warmthOffset = warmthOffset,
      bypass = isComparingStock
    )
  }

  LaunchedEffect(selectedStyle, toneOffset, warmthOffset) {
    prefs.edit()
      .putString("style", selectedStyle.name)
      .putFloat("tone_offset", toneOffset)
      .putFloat("warmth_offset", warmthOffset)
      .apply()
  }

  val uiState by controller.uiState.collectAsState()
  val thermalState by thermalGuardian.state.collectAsState()

  // iPhone-style smooth crossfade blur frame during physical hardware handoff (1x/2x ID 0 <-> 3x/6x ID 4)
  var transitionSnapshot by remember { mutableStateOf<Bitmap?>(null) }

  val textureView = remember {
    TextureView(context).apply {
      surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
          controller.onViewfinderSurfaceAvailable(st)
        }

        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
          controller.pauseCamera()
          return true
        }

        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
      }
    }
  }

  LaunchedEffect(uiState.isSwitchingHardware) {
    if (uiState.isSwitchingHardware) {
      if (textureView.isAvailable && textureView.width > 64 && textureView.height > 64) {
        val snapW = (textureView.width / 5).coerceAtLeast(96)
        val snapH = (textureView.height / 5).coerceAtLeast(128)
        transitionSnapshot = runCatching { textureView.getBitmap(snapW, snapH) }.getOrNull()
      }
    } else if (transitionSnapshot != null) {
      delay(90L)
      transitionSnapshot = null
    }
  }

  DisposableEffect(lifecycleOwner, textureView) {
    controller.previewBitmapProvider = {
      if (textureView.isAvailable) textureView.bitmap else null
    }
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> {
          thermalGuardian.start()
          if (textureView.isAvailable) {
            textureView.surfaceTexture?.let { controller.onViewfinderSurfaceAvailable(it) }
          } else {
            controller.resumeIfSurfaceReady()
          }
        }
        Lifecycle.Event.ON_STOP -> {
          controller.pauseCamera()
          thermalGuardian.stop()
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      controller.previewBitmapProvider = null
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  LaunchedEffect(showShutterBlink) {
    if (showShutterBlink) {
      delay(55L)
      showShutterBlink = false
    }
  }

  LaunchedEffect(saveBannerToken) {
    if (saveBannerToken > 0) {
      showSaveBanner = true
      delay(1300L)
      showSaveBanner = false
    }
  }

  val triggerCapture = remember(gradeParams) {
    {
      view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
      controller.capturePhoto(
        gradeParams = gradeParams,
        onShutterFlash = { showShutterBlink = true },
        onPhotoSaved = {
          saveBannerToken += 1
        },
        onError = { msg ->
          Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
      )
    }
  }

  DisposableEffect(triggerCapture) {
    registerVolumeShutter(triggerCapture)
    onDispose { registerVolumeShutter(null) }
  }

  var viewfinderBoxSize by remember { mutableStateOf(IntSize.Zero) }
  var focusTapPoint by remember { mutableStateOf<Offset?>(null) }
  var focusSessionId by remember { mutableIntStateOf(0) }
  LaunchedEffect(focusSessionId) {
    if (focusSessionId > 0) {
      delay(3400L)
      focusTapPoint = null
    }
  }

  val liveIphoneEffect = remember(gradeParams) {
    IphoneColorEngine.buildComposeRenderEffect(gradeParams)
  }

  val switchBlurAlpha by animateFloatAsState(
    targetValue = if (uiState.isSwitchingHardware && transitionSnapshot != null) 1f else 0f,
    animationSpec = tween(durationMillis = 110),
    label = "switchBlurAlpha"
  )

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBlack)
      .statusBarsPadding()
      .navigationBarsPadding()
  ) {
    // Fixed Top Bar: never pushed off-screen!
    TopCameraBar(
      uiState = uiState,
      thermalState = thermalState,
      activeStyle = selectedStyle,
      showStylesTray = showStylesTray,
      onCycleFlash = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        controller.cycleFlash()
      },
      onCycleAspect = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        controller.cycleAspect()
      },
      onCycleTimer = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        controller.cycleTimer()
      },
      onToggleGrid = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        controller.toggleGrid()
      },
      onToggleStylesTray = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        showStylesTray = !showStylesTray
        if (showStylesTray) showSensorDrawer = false
      }
    )

    // Strictly bounded center stage: mathematically guaranteed never to exceed availW or availH!
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .clipToBounds(),
      contentAlignment = Alignment.Center
    ) {
      val availW = maxWidth
      val availH = maxHeight
      val targetWToH = (1f / uiState.aspect.ratioHeightToWidth).coerceIn(0.5625f, 1.0f)

      val vfWidth = if (availW / targetWToH <= availH) availW else availH * targetWToH
      val vfHeight = if (availW / targetWToH <= availH) availW / targetWToH else availH
      // Underlying Camera2 preview stream is 9:16 for 16:9 mode, and 3:4 for both 4:3 and 1:1 Square modes
      val streamHeight = if (uiState.aspect == CaptureAspect.RATIO_1_1) vfWidth * (4f / 3f) else vfHeight

      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .size(vfWidth, vfHeight)
          .clip(RoundedCornerShape(14.dp))
          .clipToBounds()
          .background(ObsidianBlack)
          .onSizeChanged { viewfinderBoxSize = it }
      ) {
        AndroidView(
          factory = { textureView },
          modifier = Modifier
            .requiredSize(vfWidth, streamHeight)
            .graphicsLayer {
              renderEffect = liveIphoneEffect
            }
        )

        val snap = transitionSnapshot
        if (snap != null && !snap.isRecycled && switchBlurAlpha > 0.01f) {
          Image(
            bitmap = snap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
              .fillMaxSize()
              .blur(16.dp)
              .graphicsLayer { alpha = switchBlurAlpha }
          )
        }

        Box(
          modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
              awaitEachGesture {
                do {
                  val event = awaitPointerEvent()
                  if (event.changes.size >= 2) {
                    val zoomChange = event.calculateZoom()
                    if (abs(zoomChange - 1f) > 0.008f) {
                      controller.setPinchZoom(zoomChange)
                      event.changes.forEach { it.consume() }
                    }
                  }
                } while (event.changes.any { it.pressed })
              }
            }
            .pointerInput(showSensorDrawer, showStylesTray) {
              detectTapGestures { offset ->
                if (showSensorDrawer || showStylesTray) {
                  showSensorDrawer = false
                  showStylesTray = false
                  return@detectTapGestures
                }
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                focusTapPoint = offset
                focusSessionId += 1
                controller.tapToFocus(
                  viewWidth = viewfinderBoxSize.width,
                  viewHeight = viewfinderBoxSize.height,
                  tapX = offset.x,
                  tapY = offset.y
                )
              }
            }
        )

        if (uiState.showGrid) {
          Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val gridColor = Color.White.copy(alpha = 0.24f)
            drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.2f)
            drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.2f)
            drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.2f)
            drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.2f)
          }
        }

        focusTapPoint?.let { pt ->
          val halfBoxPx = with(LocalDensity.current) { 34.dp.roundToPx() }
          Box(
            modifier = Modifier
              .align(Alignment.TopStart)
              .offset {
                IntOffset(
                  (pt.x.roundToInt() - halfBoxPx).coerceAtLeast(0),
                  (pt.y.roundToInt() - halfBoxPx).coerceAtLeast(0)
                )
              }
              .size(68.dp)
              .border(1.5.dp, IphoneYellow, RoundedCornerShape(4.dp))
          )
        }

        // Single non-overlapping top HUD row inside viewfinder: single-line ellipsis + fixed HOLD RAW pill!
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .align(Alignment.TopCenter)
            .padding(horizontal = 10.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            modifier = Modifier
              .weight(1f, fill = false)
              .clip(RoundedCornerShape(20.dp))
              .background(if (showSensorDrawer) IphoneYellow else PillSurface)
              .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showSensorDrawer = !showSensorDrawer
                if (showSensorDrawer) showStylesTray = false
              }
              .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(
              imageVector = Icons.Filled.Sensors,
              contentDescription = "Sensors",
              tint = if (showSensorDrawer) ObsidianBlack else IphoneYellow,
              modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            val stylePrefix = if (isComparingStock) "RAW" else selectedStyle.title
            Text(
              text = "$stylePrefix · ${uiState.statusNote}",
              color = if (showSensorDrawer) ObsidianBlack else Color.White,
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }

          Spacer(modifier = Modifier.width(8.dp))

          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(20.dp))
              .background(if (isComparingStock) IphoneYellow else PillSurface)
              .clickable(
                interactionSource = compareInteraction,
                indication = null,
                onClick = { }
              )
              .padding(horizontal = 11.dp, vertical = 5.dp)
          ) {
            Text(
              text = if (isComparingStock) "RAW ON" else "HOLD RAW",
              color = if (isComparingStock) ObsidianBlack else Color.White,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              softWrap = false
            )
          }
        }

        if ((focusTapPoint != null || !uiState.isAutoExposure) && !showSensorDrawer && !showStylesTray) {
          ExposureControlStrip(
            isAutoExposure = uiState.isAutoExposure,
            evStops = uiState.evStops,
            minEv = uiState.minEvStops,
            maxEv = uiState.maxEvStops,
            onEvChange = {
              focusSessionId += 1
              controller.setExposureStops(it)
            },
            onResetAuto = {
              view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
              controller.resetAutoExposure()
            },
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .padding(horizontal = 16.dp, vertical = 10.dp)
          )
        }

        if (showSaveBanner) {
          Row(
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .padding(bottom = if (focusTapPoint != null || !uiState.isAutoExposure) 52.dp else 14.dp)
              .background(PillSurface, RoundedCornerShape(20.dp))
              .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Icon(
              imageVector = Icons.Filled.CheckCircle,
              contentDescription = "Saved",
              tint = ThermalGreen,
              modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = "Saved · DCIM/iRenoCam",
              color = Color.White,
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1
            )
          }
        }

        if (uiState.countdownRemaining > 0) {
          Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
          ) {
            Text(
              text = uiState.countdownRemaining.toString(),
              color = IphoneYellow,
              fontSize = 80.sp,
              fontWeight = FontWeight.Bold
            )
          }
        }

        if (showShutterBlink) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(ObsidianBlack.copy(alpha = 0.80f))
          )
        }
      }

      // Floating bottom-anchored overlays inside center stage: never push TopBar or Shutter off-screen!
      androidx.compose.animation.AnimatedVisibility(
        visible = showSensorDrawer,
        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { it / 3 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 3 },
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .padding(horizontal = 10.dp, vertical = 6.dp)
      ) {
        HardwareSensorDrawer(
          sensors = uiState.discoveredSensors,
          activeOverrideId = uiState.manualSensorOverrideId,
          activeStreamOverride = uiState.manualStreamProfileOverride,
          diagnosticReport = uiState.diagnosticReport,
          onDismiss = { showSensorDrawer = false },
          onSelectSensor = { sensor ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            controller.selectHardwareSensorDirectly(sensor)
          },
          onSelectStreamProfile = { prof ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            controller.selectStreamProfileOverride(prof)
          },
          onCopyDiagnostics = {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("iRenoCam Camera2 HAL", uiState.diagnosticReport))
            Toast.makeText(context, "Camera2 HAL diagnostics copied", Toast.LENGTH_SHORT).show()
          }
        )
      }

      androidx.compose.animation.AnimatedVisibility(
        visible = showStylesTray,
        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { it / 3 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 3 },
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .padding(horizontal = 10.dp, vertical = 6.dp)
      ) {
        PhotographicStylesPanel(
          params = gradeParams,
          onDismiss = { showStylesTray = false },
          onSelectStyle = { style ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selectedStyle = style
            toneOffset = 0f
            warmthOffset = 0f
          },
          onToneOffsetChange = { toneOffset = it },
          onWarmthOffsetChange = { warmthOffset = it },
          onResetOffsets = {
            toneOffset = 0f
            warmthOffset = 0f
          }
        )
      }
    }

    // Fixed Bottom Lens Dial & Shutter Deck: never clipped or shifted!
    if (!uiState.isFrontCamera) {
      LensSelectorDial(
        activeLens = uiState.activeLens,
        currentZoom = uiState.currentZoomRatio,
        hasUltrawide = uiState.hasUltrawide,
        hasManualOverride = uiState.manualSensorOverrideId != null,
        onSelectLens = { stop ->
          view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          controller.selectLens(stop)
        }
      )
    } else {
      Spacer(modifier = Modifier.height(6.dp))
    }

    BottomShutterDeck(
      uiState = uiState,
      onOpenGallery = {
        val uri = uiState.lastPhotoUri
        val intent = if (uri != null) {
          Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/jpeg")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        } else {
          Intent(Intent.ACTION_VIEW).apply {
            type = "image/*"
          }
        }
        runCatching { context.startActivity(intent) }
      },
      onCapture = triggerCapture,
      onFlipCamera = {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        controller.toggleFrontRear()
      }
    )
  }
}
