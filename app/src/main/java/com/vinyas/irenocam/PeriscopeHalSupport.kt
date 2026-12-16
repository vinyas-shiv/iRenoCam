package com.vinyas.irenocam

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class StreamProfile(val shortLabel: String) {
  YUV_FULL_BINNED("YUV 16M"),
  HEIC_FULL_BINNED("HEIC 16M"),
  YUV_MEDIUM_RES("YUV Med"),
  JPEG_STANDARD("JPEG"),
  SINGLE_STREAM_PREVIEW_ONLY("1-Stream")
}

internal data class CachedCameraSpecs(
  val characteristics: CameraCharacteristics,
  val previewSizes: List<Size>,
  val yuvSizes: List<Size>,
  val jpegSizes: List<Size>,
  val heicSizes: List<Size>
)

internal data class RenoSensorMap(
  val mainLogicalRearId: String,
  val dedicated1xRearId: String?,
  val frontSelfieId: String,
  val ultrawideSensorId: String?,
  val periscopeTeleSensorId: String?,
  val teleParentLogicalId: String?,
  val logicalMinZoom: Float,
  val logicalMaxZoom: Float,
  val teleParentMaxZoom: Float,
  val parentLogicalByPhysId: Map<String, String>,
  val listedIds: List<String>,
  val taggedSensors: List<DiscoveredSensorInfo>,
  val hasUltrawide: Boolean,
  val specsById: Map<String, CachedCameraSpecs> = emptyMap()
)

internal object PeriscopeHalSupport {

  fun discoverAllSensors(cameraManager: CameraManager): RenoSensorMap {
    val listedIds = runCatching { cameraManager.cameraIdList.toList() }.getOrDefault(emptyList())
    val listedSet = listedIds.toSet()
    val candidateIds = linkedSetOf<String>()
    candidateIds.addAll(listedIds)
    // Scan IDs 0..32 (covers all OPLUS/CamX IDs quickly in <3ms without redundant IPC probes)
    for (i in 0..32) {
      candidateIds.add(i.toString())
    }

    val charsById = linkedMapOf<String, CameraCharacteristics>()
    for (id in candidateIds) {
      val ch = runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull()
      if (ch != null) {
        charsById[id] = ch
      }
    }

    val parentLogicalByPhysId = linkedMapOf<String, String>()
    val initialEntries = charsById.entries.toList()
    for ((logicalId, ch) in initialEntries) {
      val pIds = runCatching { ch.physicalCameraIds }.getOrDefault(emptySet())
      for (pid in pIds) {
        if (!parentLogicalByPhysId.containsKey(pid)) {
          parentLogicalByPhysId[pid] = logicalId
        }
        if (!charsById.containsKey(pid)) {
          runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull()?.let {
            charsById[pid] = it
          }
        }
      }
    }

    val mainLogicalRearId = charsById.entries.firstOrNull {
      it.key == "0" && it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    }?.key ?: charsById.entries.firstOrNull {
      it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    }?.key ?: "0"

    val frontSelfieId = charsById.entries.firstOrNull {
      it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
    }?.key ?: "1"

    var logicalMinZoom = 1.0f
    var logicalMaxZoom = 20.0f
    charsById[mainLogicalRearId]?.let { mainCh ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        mainCh.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { zr ->
          logicalMinZoom = zr.lower
          logicalMaxZoom = zr.upper
        }
      }
    }

    val mainFocal = charsById[mainLogicalRearId]
      ?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
      ?.firstOrNull() ?: 5.59f

    val tempSensors = mutableListOf<DiscoveredSensorInfo>()
    val specsById = linkedMapOf<String, CachedCameraSpecs>()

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

      // Parse SCALER_STREAM_CONFIGURATION_MAP ONCE at startup and cache sizes so lens switches do zero IPC/parsing!
      val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
      val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
      val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
      val heicSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { map?.getOutputSizes(ImageFormat.HEIC)?.toList().orEmpty() }.getOrDefault(emptyList())
      } else {
        emptyList()
      }
      val stSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()

      specsById[id] = CachedCameraSpecs(
        characteristics = ch,
        previewSizes = stSizes,
        yuvSizes = yuvSizes,
        jpegSizes = jpegSizes,
        heicSizes = heicSizes
      )

      val combinedSizes = (yuvSizes + jpegSizes + heicSizes + stSizes)
      val largest = combinedSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
      val pixelArr = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
      val maxW = largest?.width ?: pixelArr?.width ?: 0
      val maxH = largest?.height ?: pixelArr?.height ?: 0

      tempSensors.add(
        DiscoveredSensorInfo(
          cameraId = id,
          isFront = isFront,
          isInCameraIdList = listedSet.contains(id),
          parentLogicalId = parentLogicalByPhysId[id],
          isLogicalMultiCamera = isLogical,
          focalMm = focal,
          eq35mm = eq35,
          aperture = aperture,
          maxWidth = maxW,
          maxHeight = maxH,
          hasYuv = yuvSizes.isNotEmpty(),
          hasJpeg = jpegSizes.isNotEmpty(),
          hasHeic = heicSizes.isNotEmpty(),
          roleTag = if (isFront) "Front Selfie" else if (id == mainLogicalRearId) "Logical Rear" else "Rear Aux"
        )
      )
    }

    val rearAux = tempSensors.filter { !it.isFront && it.cameraId != mainLogicalRearId && it.maxWidth > 0 }
    var bestUwId: String? = null
    var bestUwScore = -1
    var bestTeleId: String? = null
    var bestTeleScore = -1
    var bestPhys1xId: String? = null

    for (s in rearAux) {
      var uwScore = 0
      if (s.focalMm in 0.8f..3.6f || s.eq35mm in 10f..21f || (s.focalMm > 0f && s.focalMm < mainFocal * 0.78f)) uwScore += 110
      if (s.maxWidth in 3100..3400) uwScore += 65
      if (s.aperture in 2.15f..2.32f) uwScore += 35

      var teleScore = 0
      if (s.focalMm >= 6.8f || s.eq35mm >= 40f || (s.focalMm > mainFocal + 0.85f && mainFocal > 0f)) teleScore += 140
      if (s.maxWidth in 4500..4780 || s.maxWidth >= 6400) teleScore += 90
      if (s.aperture in 1.98f..3.10f && abs(s.focalMm - mainFocal) > 0.45f) teleScore += 80
      if (!s.isLogicalMultiCamera) teleScore += 20

      val isParentOfOtherSensors = parentLogicalByPhysId.values.any { it == s.cameraId }
      val isLikely1xClone = !isParentOfOtherSensors &&
        !s.isLogicalMultiCamera &&
        abs(s.focalMm - mainFocal) < 0.35f &&
        s.aperture in 1.70f..1.95f &&
        s.maxWidth in 4000..4160

      if (isLikely1xClone && bestPhys1xId == null) {
        bestPhys1xId = s.cameraId
      } else if (teleScore >= 50 && teleScore >= uwScore) {
        if (teleScore > bestTeleScore) {
          bestTeleScore = teleScore
          bestTeleId = s.cameraId
        }
      } else if (uwScore >= 50) {
        if (uwScore > bestUwScore) {
          bestUwScore = uwScore
          bestUwId = s.cameraId
        }
      }
    }

    if (bestTeleId == null) {
      val remaining = rearAux.filter { it.cameraId != bestUwId && it.cameraId != bestPhys1xId }
      bestTeleId = remaining.maxByOrNull {
        it.focalMm * 100f + it.aperture * 10f + it.maxWidth * 0.001f + (if (!it.isLogicalMultiCamera) 5f else 0f)
      }?.cameraId
    }

    val teleParentLogicalId = bestTeleId?.let { parentLogicalByPhysId[it] }
      ?.takeIf { it != mainLogicalRearId && charsById.containsKey(it) }

    var teleParentMaxZoom = logicalMaxZoom
    if (teleParentLogicalId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      charsById[teleParentLogicalId]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { zr ->
        teleParentMaxZoom = zr.upper
      }
    }

    val taggedSensors = tempSensors.map { s ->
      val tag = when {
        s.isFront -> "Front IMX709"
        s.cameraId == bestTeleId -> "3x OV64B"
        s.cameraId == teleParentLogicalId -> "Wide+Tele Cluster"
        s.cameraId == bestUwId -> "0.6x IMX355"
        s.cameraId == bestPhys1xId -> "1x IMX890 Phys"
        s.cameraId == mainLogicalRearId -> "Wide+UW Main"
        else -> "Rear Aux"
      }
      s.copy(roleTag = tag)
    }

    return RenoSensorMap(
      mainLogicalRearId = mainLogicalRearId,
      dedicated1xRearId = bestPhys1xId,
      frontSelfieId = frontSelfieId,
      ultrawideSensorId = bestUwId,
      periscopeTeleSensorId = bestTeleId,
      teleParentLogicalId = teleParentLogicalId,
      logicalMinZoom = logicalMinZoom,
      logicalMaxZoom = max(logicalMaxZoom, teleParentMaxZoom),
      teleParentMaxZoom = teleParentMaxZoom,
      parentLogicalByPhysId = parentLogicalByPhysId,
      listedIds = listedIds,
      taggedSensors = taggedSensors,
      hasUltrawide = logicalMinZoom <= 0.85f || bestUwId != null,
      specsById = specsById
    )
  }

  fun buildDiagnosticSummary(
    context: Context,
    listedIds: List<String>,
    periscopeId: String?,
    teleParentId: String? = null,
    ultrawideId: String?,
    minZoom: Float,
    maxZoom: Float,
    sessionDiag: String,
    sensors: List<DiscoveredSensorInfo>
  ): String {
    val sb = StringBuilder()
    sb.append("pkg=").append(context.packageName)
    sb.append(" | idList=[").append(listedIds.joinToString(",")).append("]")
    sb.append(" | tele=").append(periscopeId ?: "NONE")
    sb.append("(p=").append(teleParentId ?: "-").append(")")
    sb.append(" | uw=").append(ultrawideId ?: "NONE")
    sb.append(" | zoom=").append(String.format(Locale.US, "%.2f..%.1f", minZoom, maxZoom))
    sb.append("\nsession=").append(sessionDiag)
    sb.append("\nSensors (").append(sensors.size).append("):\n")
    for (s in sensors) {
      sb.append("• ID ").append(s.cameraId)
        .append(" [").append(s.roleTag).append("]")
        .append(" ").append(String.format(Locale.US, "%.2fmm", s.focalMm))
        .append(" f/").append(String.format(Locale.US, "%.2f", s.aperture))
        .append(" ").append(s.maxWidth).append("x").append(s.maxHeight)
        .append(" list=").append(if (s.isInCameraIdList) "Y" else "N")
        .append(" pOf=").append(s.parentLogicalId ?: "-")
        .append(" Y/H/J=").append(if (s.hasYuv) "1" else "0")
        .append("/").append(if (s.hasHeic) "1" else "0")
        .append("/").append(if (s.hasJpeg) "1" else "0")
        .append("\n")
    }
    return sb.toString().trim()
  }

  fun chooseReaderFromCached(
    specCache: CachedCameraSpecs?,
    openCache: CachedCameraSpecs?,
    specChars: CameraCharacteristics,
    openChars: CameraCharacteristics,
    is169: Boolean,
    profile: StreamProfile
  ): Pair<ImageReader, Int>? {
    if (profile == StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) return null
    if (specCache == null || openCache == null) {
      return chooseReaderForProfile(specChars, openChars, is169, profile)
    }

    val targetRatio = if (is169) 16f / 9f else 4f / 3f

    fun pickFromLists(sList: List<Size>, oList: List<Size>, maxDimCap: Int): Size? {
      val shared = if (specCache !== openCache && sList.isNotEmpty() && oList.isNotEmpty()) {
        sList.filter { s -> oList.any { it.width == s.width && it.height == s.height } }
      } else {
        emptyList()
      }
      val pool = shared.ifEmpty { sList.ifEmpty { oList } }
      if (pool.isEmpty()) return null
      val ratioMatched = pool.filter { s ->
        val r = max(s.width, s.height).toFloat() / min(s.width, s.height).coerceAtLeast(1)
        abs(r - targetRatio) < 0.09f && max(s.width, s.height) <= maxDimCap
      }
      return ratioMatched.maxByOrNull { it.width.toLong() * it.height.toLong() }
        ?: pool.filter { max(it.width, it.height) <= maxDimCap }
          .maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    return when (profile) {
      StreamProfile.YUV_FULL_BINNED -> {
        val sz = pickFromLists(specCache.yuvSizes, openCache.yuvSizes, 4780) ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2), ImageFormat.YUV_420_888)
      }
      StreamProfile.HEIC_FULL_BINNED -> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val sz = pickFromLists(specCache.heicSizes, openCache.heicSizes, 4780) ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.HEIC, 2), ImageFormat.HEIC)
      }
      StreamProfile.YUV_MEDIUM_RES -> {
        val sz = pickFromLists(specCache.yuvSizes, openCache.yuvSizes, 3300)
          ?: pickFromLists(specCache.yuvSizes, openCache.yuvSizes, 1920)
          ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2), ImageFormat.YUV_420_888)
      }
      StreamProfile.JPEG_STANDARD -> {
        val sz = pickFromLists(specCache.jpegSizes, openCache.jpegSizes, 4780) ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.JPEG, 2), ImageFormat.JPEG)
      }
      StreamProfile.SINGLE_STREAM_PREVIEW_ONLY -> null
    }
  }

  fun choosePreviewSizeFromCached(
    specCache: CachedCameraSpecs?,
    openCache: CachedCameraSpecs?,
    specChars: CameraCharacteristics,
    openChars: CameraCharacteristics,
    is169: Boolean,
    maxDimCap: Int
  ): Size {
    if (specCache == null || openCache == null) {
      return chooseOptimalPreviewSize(specChars, openChars, is169, maxDimCap)
    }
    val targetRatio = if (is169) 16f / 9f else 4f / 3f
    val specSizes = specCache.previewSizes
    val openSizes = openCache.previewSizes
    val shared = if (specCache !== openCache && openSizes.isNotEmpty()) {
      specSizes.filter { s -> openSizes.any { it.width == s.width && it.height == s.height } }
    } else {
      specSizes
    }
    val pool = shared.ifEmpty { specSizes.ifEmpty { openSizes } }
    if (pool.isEmpty()) return if (is169) Size(1920, 1080) else Size(1440, 1080)

    val matching = pool.filter { s ->
      val r = max(s.width, s.height).toFloat() / min(s.width, s.height).coerceAtLeast(1)
      abs(r - targetRatio) < 0.08f && max(s.width, s.height) <= maxDimCap
    }
    return matching.maxByOrNull { it.width.toLong() * it.height.toLong() }
      ?: pool.filter { max(it.width, it.height) <= maxDimCap }
        .maxByOrNull { it.width.toLong() * it.height.toLong() }
      ?: pool.first()
  }

  fun chooseReaderForProfile(
    specChars: CameraCharacteristics,
    openChars: CameraCharacteristics,
    is169: Boolean,
    profile: StreamProfile
  ): Pair<ImageReader, Int>? {
    if (profile == StreamProfile.SINGLE_STREAM_PREVIEW_ONLY) return null

    val targetRatio = if (is169) 16f / 9f else 4f / 3f
    val specMap = specChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val openMap = openChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)

    fun pickSize(format: Int, maxDimCap: Int): Size? {
      val sList = runCatching { specMap?.getOutputSizes(format)?.toList().orEmpty() }.getOrDefault(emptyList())
      val oList = runCatching { openMap?.getOutputSizes(format)?.toList().orEmpty() }.getOrDefault(emptyList())
      val shared = if (specChars !== openChars && sList.isNotEmpty() && oList.isNotEmpty()) {
        sList.filter { s -> oList.any { it.width == s.width && it.height == s.height } }
      } else {
        emptyList()
      }
      val pool = shared.ifEmpty { sList.ifEmpty { oList } }
      if (pool.isEmpty()) return null
      val ratioMatched = pool.filter { s ->
        val r = max(s.width, s.height).toFloat() / min(s.width, s.height).coerceAtLeast(1)
        abs(r - targetRatio) < 0.09f && max(s.width, s.height) <= maxDimCap
      }
      return ratioMatched.maxByOrNull { it.width.toLong() * it.height.toLong() }
        ?: pool.filter { max(it.width, it.height) <= maxDimCap }
          .maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    return when (profile) {
      StreamProfile.YUV_FULL_BINNED -> {
        val sz = pickSize(ImageFormat.YUV_420_888, 4780) ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2), ImageFormat.YUV_420_888)
      }
      StreamProfile.HEIC_FULL_BINNED -> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val heicSz = pickSize(ImageFormat.HEIC, 4780) ?: return null
        Pair(ImageReader.newInstance(heicSz.width, heicSz.height, ImageFormat.HEIC, 2), ImageFormat.HEIC)
      }
      StreamProfile.YUV_MEDIUM_RES -> {
        val sz = pickSize(ImageFormat.YUV_420_888, 3300)
          ?: pickSize(ImageFormat.YUV_420_888, 1920)
          ?: return null
        Pair(ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2), ImageFormat.YUV_420_888)
      }
      StreamProfile.JPEG_STANDARD -> {
        val jpgSz = pickSize(ImageFormat.JPEG, 4780) ?: return null
        Pair(ImageReader.newInstance(jpgSz.width, jpgSz.height, ImageFormat.JPEG, 2), ImageFormat.JPEG)
      }
      StreamProfile.SINGLE_STREAM_PREVIEW_ONLY -> null
    }
  }

  fun chooseOptimalPreviewSize(
    specChars: CameraCharacteristics,
    openChars: CameraCharacteristics,
    is169: Boolean,
    maxDimCap: Int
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
      abs(r - targetRatio) < 0.08f && max(s.width, s.height) <= maxDimCap
    }
    return matching.maxByOrNull { it.width.toLong() * it.height.toLong() }
      ?: pool.filter { max(it.width, it.height) <= maxDimCap }
        .maxByOrNull { it.width.toLong() * it.height.toLong() }
      ?: pool.first()
  }

  fun yuv420ToJpegBytes(image: Image, quality: Int): ByteArray? {
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0 || image.planes.size < 3) return null

    val yPlane = image.planes[0]
    val uPlane = image.planes[1]
    val vPlane = image.planes[2]

    val yBuf = yPlane.buffer.apply { rewind() }
    val uBuf = uPlane.buffer.apply { rewind() }
    val vBuf = vPlane.buffer.apply { rewind() }

    val yRowStride = yPlane.rowStride
    val yPixelStride = yPlane.pixelStride
    val uRowStride = uPlane.rowStride
    val uPixelStride = uPlane.pixelStride
    val vRowStride = vPlane.rowStride
    val vPixelStride = vPlane.pixelStride

    val chromaW = width / 2
    val chromaH = height / 2
    val nv21 = ByteArray(width * height + 2 * chromaW * chromaH)
    var outPos = 0

    if (yPixelStride == 1) {
      for (row in 0 until height) {
        yBuf.position(row * yRowStride)
        yBuf.get(nv21, outPos, width)
        outPos += width
      }
    } else {
      for (row in 0 until height) {
        val rowBase = row * yRowStride
        for (col in 0 until width) {
          nv21[outPos++] = yBuf.get(rowBase + col * yPixelStride)
        }
      }
    }

    for (row in 0 until chromaH) {
      val vRowBase = row * vRowStride
      val uRowBase = row * uRowStride
      for (col in 0 until chromaW) {
        nv21[outPos++] = vBuf.get(vRowBase + col * vPixelStride)
        nv21[outPos++] = uBuf.get(uRowBase + col * uPixelStride)
      }
    }

    val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
    val out = ByteArrayOutputStream(width * height / 3)
    return if (yuvImage.compressToJpeg(Rect(0, 0, width, height), quality, out)) {
      out.toByteArray()
    } else {
      null
    }
  }

  fun resolveExifOrSensorRotation(jpegBytes: ByteArray, sensorOrientation: Int): Int {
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
}
