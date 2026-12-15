package com.vinyas.irenocam

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CheckCircle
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
import androidx.compose.ui.text.font.FontWeight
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

private val IphoneYellow = Color(0xFFFFD60A)
private val ObsidianBlack = Color(0xFF000000)
private val PillSurface = Color(0xBF1C1C1E)
private val ThermalGreen = Color(0xFF30D158)
private val ThermalAmber = Color(0xFFFF9F0A)
private val ThermalRed = Color(0xFFFF453A)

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

    DisposableEffect(lifecycleOwner, textureView) {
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
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(showShutterBlink) {
        if (showShutterBlink) {
            delay(60L)
            showShutterBlink = false
        }
    }

    LaunchedEffect(saveBannerToken) {
        if (saveBannerToken > 0) {
            showSaveBanner = true
            delay(1400L)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBlack)
            .statusBarsPadding()
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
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

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            val outerWidthToHeight = (1f / uiState.aspect.ratioHeightToWidth).coerceIn(0.56f, 1.0f)
            val streamWidthToHeight = if (uiState.aspect == CaptureAspect.RATIO_16_9) 9f / 16f else 3f / 4f

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(outerWidthToHeight)
                    .clip(RoundedCornerShape(14.dp))
                    .clipToBounds()
                    .background(ObsidianBlack)
                    .onSizeChanged { viewfinderBoxSize = it }
            ) {
                AndroidView(
                    factory = { textureView },
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(unbounded = true)
                        .aspectRatio(streamWidthToHeight)
                        .graphicsLayer {
                            renderEffect = liveIphoneEffect
                        }
                )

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
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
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
                        val gridColor = Color.White.copy(alpha = 0.25f)
                        drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.2f)
                        drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.2f)
                        drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.2f)
                        drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.2f)
                    }
                }

                focusTapPoint?.let { pt ->
                    val halfBoxPx = with(LocalDensity.current) { 36.dp.roundToPx() }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset {
                                IntOffset(
                                    (pt.x.roundToInt() - halfBoxPx).coerceAtLeast(0),
                                    (pt.y.roundToInt() - halfBoxPx).coerceAtLeast(0)
                                )
                            }
                            .size(72.dp)
                            .border(1.5.dp, IphoneYellow, RoundedCornerShape(4.dp))
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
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
                    Text(
                        text = if (isComparingStock) {
                            "STOCK"
                        } else {
                            "iPhone ${selectedStyle.title}"
                        },
                        color = if (showSensorDrawer) ObsidianBlack else if (isComparingStock) Color.White else IphoneYellow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = " · ${uiState.statusNote}",
                        color = if (showSensorDrawer) ObsidianBlack else Color.White.copy(alpha = 0.88f),
                        fontSize = 11.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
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
                        fontWeight = FontWeight.Bold
                    )
                }

                if (focusTapPoint != null || !uiState.isAutoExposure) {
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
                            .padding(horizontal = 18.dp, vertical = 10.dp)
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
                            fontWeight = FontWeight.SemiBold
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
                            fontSize = 84.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (showShutterBlink) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ObsidianBlack.copy(alpha = 0.82f))
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showSensorDrawer,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            HardwareSensorDrawer(
                sensors = uiState.discoveredSensors,
                activeOverrideId = uiState.manualSensorOverrideId,
                packageName = context.packageName,
                onSelectSensor = { sensor ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    controller.selectHardwareSensorDirectly(sensor)
                }
            )
        }

        AnimatedVisibility(
            visible = showStylesTray,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            PhotographicStylesPanel(
                params = gradeParams,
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
            Spacer(modifier = Modifier.height(8.dp))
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

@Composable
private fun HardwareSensorDrawer(
    sensors: List<DiscoveredSensorInfo>,
    activeOverrideId: String?,
    packageName: String,
    onSelectSensor: (DiscoveredSensorInfo?) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .background(Color(0xFF141416), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Text(
            text = "DISCOVERED CAMERA2 SENSORS (${sensors.size}) · PKG: $packageName",
            color = IphoneYellow,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Tap any hardware Camera ID below to stream directly from that physical sensor:",
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 10.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            item {
                val isAuto = activeOverrideId == null
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isAuto) IphoneYellow else Color(0xFF262629))
                        .clickable { onSelectSensor(null) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Auto Dial",
                        color = if (isAuto) ObsidianBlack else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            items(sensors) { s ->
                val isSelected = activeOverrideId == s.cameraId
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) IphoneYellow else Color(0xFF262629))
                        .clickable { onSelectSensor(s) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = s.shortSummary,
                        color = if (isSelected) ObsidianBlack else Color.White,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun TopCameraBar(
    uiState: CameraUiState,
    thermalState: ThermalSnapshot,
    activeStyle: PhotographicStyle,
    showStylesTray: Boolean,
    onCycleFlash: () -> Unit,
    onCycleAspect: () -> Unit,
    onCycleTimer: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleStylesTray: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = if (uiState.flashSetting != FlashSetting.OFF) {
                    IphoneYellow.copy(alpha = 0.22f)
                } else {
                    PillSurface
                },
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onCycleFlash)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val icon = when (uiState.flashSetting) {
                        FlashSetting.OFF -> Icons.Filled.FlashOff
                        FlashSetting.AUTO -> Icons.Filled.FlashAuto
                        FlashSetting.ON -> Icons.Filled.FlashOn
                        FlashSetting.TORCH -> Icons.Filled.Highlight
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = "Flash",
                        tint = if (uiState.flashSetting == FlashSetting.OFF) Color.White else IphoneYellow,
                        modifier = Modifier.size(16.dp)
                    )
                    if (uiState.flashSetting != FlashSetting.OFF) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = uiState.flashSetting.label,
                            color = IphoneYellow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Surface(
                color = PillSurface,
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onCycleAspect)
            ) {
                Text(
                    text = uiState.aspect.label,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                )
            }

            Surface(
                color = if (uiState.timerSeconds > 0) IphoneYellow.copy(alpha = 0.22f) else PillSurface,
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onCycleTimer)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Timer,
                        contentDescription = "Timer",
                        tint = if (uiState.timerSeconds > 0) IphoneYellow else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    if (uiState.timerSeconds > 0) {
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "${uiState.timerSeconds}s",
                            color = IphoneYellow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Surface(
                color = if (uiState.showGrid) IphoneYellow.copy(alpha = 0.22f) else PillSurface,
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onToggleGrid)
            ) {
                Icon(
                    imageVector = Icons.Filled.GridOn,
                    contentDescription = "Grid",
                    tint = if (uiState.showGrid) IphoneYellow else Color.White.copy(alpha = 0.65f),
                    modifier = Modifier
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .size(16.dp)
                )
            }

            Surface(
                color = if (showStylesTray) IphoneYellow else PillSurface,
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onToggleStylesTray)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = "Photographic Styles",
                        tint = if (showStylesTray) ObsidianBlack else IphoneYellow,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = activeStyle.title,
                        color = if (showStylesTray) ObsidianBlack else IphoneYellow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        val dotColor = when (thermalState.tier) {
            ThermalTier.COOL -> ThermalGreen
            ThermalTier.WARM_ECO -> ThermalAmber
            ThermalTier.THERMAL_GUARD -> ThermalRed
        }
        val aeLabel = if (uiState.isAutoExposure) {
            "Auto AE"
        } else {
            String.format(Locale.US, "Manual %+.1f EV", uiState.evStops)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = String.format(
                    Locale.US,
                    "%.1f°C · %s · %d Sensors Unlocked",
                    thermalState.tempCelsius,
                    aeLabel,
                    uiState.discoveredSensors.size
                ),
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun ExposureControlStrip(
    isAutoExposure: Boolean,
    evStops: Float,
    minEv: Float,
    maxEv: Float,
    onEvChange: (Float) -> Unit,
    onResetAuto: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .background(PillSurface, RoundedCornerShape(22.dp))
            .padding(horizontal = 12.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.WbSunny,
            contentDescription = "Exposure EV",
            tint = IphoneYellow,
            modifier = Modifier
                .size(16.dp)
                .clickable(onClick = onResetAuto)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Slider(
            value = evStops.coerceIn(minEv, maxEv),
            onValueChange = onEvChange,
            valueRange = minEv..maxEv,
            modifier = Modifier
                .weight(1f)
                .height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = IphoneYellow,
                activeTrackColor = IphoneYellow,
                inactiveTrackColor = Color.White.copy(alpha = 0.22f)
            )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (isAutoExposure) IphoneYellow else Color(0xFF2C2C2E))
                .clickable(onClick = onResetAuto)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = if (isAutoExposure) {
                    "AUTO"
                } else {
                    String.format(Locale.US, "%+.1f · AUTO", evStops)
                },
                color = if (isAutoExposure) ObsidianBlack else IphoneYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun PhotographicStylesPanel(
    params: ColorGradeParams,
    onSelectStyle: (PhotographicStyle) -> Unit,
    onToneOffsetChange: (Float) -> Unit,
    onWarmthOffsetChange: (Float) -> Unit,
    onResetOffsets: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .background(Color(0xFF141416), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "PHOTOGRAPHIC STYLES · ${params.style.title.uppercase(Locale.US)}",
                    color = IphoneYellow,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = params.style.subtitle,
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 10.sp
                )
            }
            if (params.toneOffset != 0f || params.warmthOffset != 0f) {
                Text(
                    text = "Reset",
                    color = IphoneYellow,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onResetOffsets)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            items(PhotographicStyle.entries) { style ->
                val isSelected = style == params.style
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isSelected) IphoneYellow else Color(0xFF262629))
                        .clickable { onSelectStyle(style) }
                        .padding(horizontal = 13.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = style.title,
                        color = if (isSelected) ObsidianBlack else Color.White,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Tone ${params.effectiveToneDisplay}",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 11.sp,
                modifier = Modifier.width(68.dp)
            )
            Slider(
                value = params.toneOffset,
                onValueChange = onToneOffsetChange,
                valueRange = -35f..35f,
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = IphoneYellow
                )
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Warmth ${params.effectiveWarmthDisplay}",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 11.sp,
                modifier = Modifier.width(78.dp)
            )
            Slider(
                value = params.warmthOffset,
                onValueChange = onWarmthOffsetChange,
                valueRange = -35f..35f,
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = IphoneYellow
                )
            )
        }
    }
}

@Composable
private fun LensSelectorDial(
    activeLens: RenoLensStop,
    currentZoom: Float,
    hasUltrawide: Boolean,
    hasManualOverride: Boolean,
    onSelectLens: (RenoLensStop) -> Unit
) {
    val stops = remember(hasUltrawide) {
        RenoLensStop.entries.filter { stop ->
            stop != RenoLensStop.ULTRAWIDE || hasUltrawide
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .background(PillSurface, RoundedCornerShape(24.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (stop in stops) {
                val isSelected = !hasManualOverride && stop == activeLens
                val displayLabel = if (isSelected &&
                    abs(currentZoom - stop.targetZoom) > 0.12f
                ) {
                    String.format(Locale.US, "%.1fx", currentZoom)
                } else {
                    stop.label
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(if (isSelected) 40.dp else 33.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) Color(0xFF2C2C2E) else Color.Black.copy(alpha = 0.45f)
                        )
                        .border(
                            width = if (isSelected) 1.2.dp else 0.dp,
                            color = if (isSelected) IphoneYellow else Color.Transparent,
                            shape = CircleShape
                        )
                        .clickable { onSelectLens(stop) }
                ) {
                    Text(
                        text = displayLabel,
                        color = if (isSelected) IphoneYellow else Color.White,
                        fontSize = if (isSelected) 12.sp else 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomShutterDeck(
    uiState: CameraUiState,
    onOpenGallery: () -> Unit,
    onCapture: () -> Unit,
    onFlipCamera: () -> Unit
) {
    val shutterInteraction = remember { MutableInteractionSource() }
    val isPressed by shutterInteraction.collectIsPressedAsState()
    val innerScale by animateFloatAsState(
        targetValue = if (isPressed || uiState.isCapturing) 0.86f else 1.0f,
        label = "shutterScale"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1C1C1E))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenGallery)
        ) {
            val thumb = uiState.lastThumbnail
            if (thumb != null && !thumb.isRecycled) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = "Last photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.PhotoLibrary,
                    contentDescription = "Gallery",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(76.dp)
                .border(3.5.dp, Color.White, CircleShape)
                .padding(6.dp)
                .graphicsLayer {
                    scaleX = innerScale
                    scaleY = innerScale
                }
                .clip(CircleShape)
                .background(if (uiState.isCapturing) IphoneYellow else Color.White)
                .clickable(
                    interactionSource = shutterInteraction,
                    indication = null,
                    enabled = !uiState.isCapturing,
                    onClick = onCapture
                )
        ) {}

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Color(0xFF1C1C1E))
                .clickable(onClick = onFlipCamera)
        ) {
            Icon(
                imageVector = Icons.Filled.Cameraswitch,
                contentDescription = "Switch Camera",
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun PermissionGateScreen(onRequest: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBlack)
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "iRenoCam",
                color = IphoneYellow,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Grant camera access to enable Oppo Reno 10 Pro+ optical lenses and live Adreno GPU iPhone color science.",
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(22.dp))
            Button(
                onClick = onRequest,
                colors = ButtonDefaults.buttonColors(
                    containerColor = IphoneYellow,
                    contentColor = ObsidianBlack
                )
            ) {
                Text(text = "Enable Camera", fontWeight = FontWeight.Bold)
            }
        }
    }
}
