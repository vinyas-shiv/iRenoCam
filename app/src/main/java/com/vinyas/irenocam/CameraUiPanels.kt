package com.vinyas.irenocam

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun HardwareSensorDrawer(
  sensors: List<DiscoveredSensorInfo>,
  activeOverrideId: String?,
  activeStreamOverride: StreamProfile?,
  diagnosticReport: String,
  onDismiss: () -> Unit,
  onSelectSensor: (DiscoveredSensorInfo?) -> Unit,
  onSelectStreamProfile: (StreamProfile?) -> Unit,
  onCopyDiagnostics: () -> Unit
) {
  val diagScroll = rememberScrollState()
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .background(DrawerSurface)
      .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
      .padding(11.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = "CAMERA2 HAL · ${sensors.size} SENSORS",
        color = IphoneYellow,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f)
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
          modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF262629))
            .clickable(onClick = onCopyDiagnostics)
            .padding(horizontal = 9.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Icon(
            imageVector = Icons.Filled.ContentCopy,
            contentDescription = "Copy Diagnostics",
            tint = IphoneYellow,
            modifier = Modifier.size(12.dp)
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = "Copy Diag",
            color = IphoneYellow,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
          )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Box(
          modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(0xFF262629))
            .clickable(onClick = onDismiss),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = "Close",
            tint = Color.White,
            modifier = Modifier.size(14.dp)
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(8.dp))

    LazyRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      contentPadding = PaddingValues(horizontal = 2.dp)
    ) {
      item {
        val isAuto = activeOverrideId == null
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (isAuto) IphoneYellow else Color(0xFF262629))
            .clickable { onSelectSensor(null) }
            .padding(horizontal = 11.dp, vertical = 5.dp)
        ) {
          Text(
            text = "Auto Dial",
            color = if (isAuto) ObsidianBlack else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
          )
        }
      }
      items(sensors) { s ->
        val isSelected = activeOverrideId == s.cameraId
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) IphoneYellow else Color(0xFF262629))
            .clickable { onSelectSensor(s) }
            .padding(horizontal = 11.dp, vertical = 5.dp)
        ) {
          Text(
            text = s.shortSummary,
            color = if (isSelected) ObsidianBlack else Color.White,
            fontSize = 10.5.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(6.dp))

    LazyRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      contentPadding = PaddingValues(horizontal = 2.dp)
    ) {
      item {
        val isAutoFmt = activeStreamOverride == null
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (isAutoFmt) IphoneYellow.copy(alpha = 0.88f) else Color(0xFF202024))
            .clickable { onSelectStreamProfile(null) }
            .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
          Text(
            text = "Fmt: Auto",
            color = if (isAutoFmt) ObsidianBlack else Color.White.copy(alpha = 0.85f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
          )
        }
      }
      items(StreamProfile.entries) { prof ->
        val isSelected = activeStreamOverride == prof
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) IphoneYellow.copy(alpha = 0.88f) else Color(0xFF202024))
            .clickable { onSelectStreamProfile(prof) }
            .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
          Text(
            text = prof.shortLabel,
            color = if (isSelected) ObsidianBlack else Color.White.copy(alpha = 0.85f),
            fontSize = 10.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(6.dp))

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 64.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(Color(0xFF0A0A0C))
        .padding(horizontal = 8.dp, vertical = 5.dp)
        .verticalScroll(diagScroll)
    ) {
      Text(
        text = diagnosticReport,
        color = Color.White.copy(alpha = 0.78f),
        fontSize = 9.sp,
        lineHeight = 12.sp,
        fontFamily = FontFamily.Monospace
      )
    }
  }
}

@Composable
internal fun TopCameraBar(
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
      .padding(horizontal = 12.dp, vertical = 5.dp)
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
              fontWeight = FontWeight.SemiBold,
              maxLines = 1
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
          maxLines = 1,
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
              fontWeight = FontWeight.Bold,
              maxLines = 1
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
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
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
        .padding(top = 3.dp),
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
        fontSize = 10.sp,
        maxLines = 1
      )
    }
  }
}

@Composable
internal fun ExposureControlStrip(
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
        fontWeight = FontWeight.Bold,
        maxLines = 1
      )
    }
  }
}

@Composable
internal fun PhotographicStylesPanel(
  params: ColorGradeParams,
  onDismiss: () -> Unit,
  onSelectStyle: (PhotographicStyle) -> Unit,
  onToneOffsetChange: (Float) -> Unit,
  onWarmthOffsetChange: (Float) -> Unit,
  onResetOffsets: () -> Unit
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .background(DrawerSurface)
      .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
      .padding(12.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "PHOTOGRAPHIC STYLES · ${params.style.title.uppercase(Locale.US)}",
          color = IphoneYellow,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = params.style.subtitle,
          color = Color.White.copy(alpha = 0.68f),
          fontSize = 10.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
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
          Spacer(modifier = Modifier.width(6.dp))
        }
        Box(
          modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(0xFF262629))
            .clickable(onClick = onDismiss),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = "Close",
            tint = Color.White,
            modifier = Modifier.size(14.dp)
          )
        }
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
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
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
        fontSize = 10.5.sp,
        maxLines = 1,
        modifier = Modifier.width(66.dp)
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
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = "Warmth ${params.effectiveWarmthDisplay}",
        color = Color.White.copy(alpha = 0.85f),
        fontSize = 10.5.sp,
        maxLines = 1,
        modifier = Modifier.width(74.dp)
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
internal fun LensSelectorDial(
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
      .padding(vertical = 6.dp),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Row(
      modifier = Modifier
        .background(PillSurface, RoundedCornerShape(24.dp))
        .padding(horizontal = 8.dp, vertical = 4.dp),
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
            .size(if (isSelected) 38.dp else 32.dp)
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
            fontSize = if (isSelected) 11.5.sp else 11.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
          )
        }
      }
    }
  }
}

@Composable
internal fun BottomShutterDeck(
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
      .padding(horizontal = 32.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .size(50.dp)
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
          modifier = Modifier.size(23.dp)
        )
      }
    }

    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .size(74.dp)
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
        .size(50.dp)
        .clip(CircleShape)
        .background(Color(0xFF1C1C1E))
        .clickable(onClick = onFlipCamera)
    ) {
      Icon(
        imageVector = Icons.Filled.Cameraswitch,
        contentDescription = "Switch Camera",
        tint = Color.White,
        modifier = Modifier.size(25.dp)
      )
    }
  }
}

@Composable
internal fun PermissionGateScreen(onRequest: () -> Unit) {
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
