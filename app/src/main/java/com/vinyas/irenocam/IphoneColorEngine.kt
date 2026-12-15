package com.vinyas.irenocam

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.media.MediaScannerConnection
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

enum class PhotographicStyle(
    val title: String,
    val defaultTone: Float,
    val defaultWarmth: Float,
    val vibrance: Float,
    val subtitle: String
) {
    STANDARD(
        title = "Standard",
        defaultTone = 0f,
        defaultWarmth = 10f,
        vibrance = 0.08f,
        subtitle = "True-to-life iPhone Smart HDR warm-neutral balance"
    ),
    RICH_CONTRAST(
        title = "Rich Contrast",
        defaultTone = -28f,
        defaultWarmth = 12f,
        vibrance = 0.11f,
        subtitle = "Deeper shadows, crisp midtones & dramatic depth"
    ),
    VIBRANT(
        title = "Vibrant",
        defaultTone = 12f,
        defaultWarmth = 8f,
        vibrance = 0.24f,
        subtitle = "Vivid skies & foliage with protected natural skin tones"
    ),
    WARM(
        title = "Warm",
        defaultTone = 0f,
        defaultWarmth = 34f,
        vibrance = 0.10f,
        subtitle = "Golden-hour amber undertones"
    ),
    COOL(
        title = "Cool",
        defaultTone = 0f,
        defaultWarmth = -26f,
        vibrance = 0.08f,
        subtitle = "Clean, crisp editorial blue undertones"
    )
}

enum class CaptureAspect(val label: String, val ratioHeightToWidth: Float) {
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_1_1("1:1", 1f)
}

data class ColorGradeParams(
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val toneOffset: Float = 0f,
    val warmthOffset: Float = 0f,
    val bypass: Boolean = false
) {
    val effectiveToneDisplay: Int
        get() = (style.defaultTone + toneOffset).toInt().coerceIn(-50, 50)

    val effectiveWarmthDisplay: Int
        get() = (style.defaultWarmth + warmthOffset).toInt().coerceIn(-50, 50)

    val normalizedTone: Float
        get() = ((style.defaultTone + toneOffset) / 50f).coerceIn(-1f, 1f)

    val normalizedWarmth: Float
        get() = ((style.defaultWarmth + warmthOffset) / 50f).coerceIn(-1f, 1f)

    val normalizedVibrance: Float
        get() = style.vibrance
}

object IphoneColorEngine {

    private const val AGSL_IPHONE_VIEWFINDER_SHADER = """
        uniform shader content;
        uniform float uTone;
        uniform float uWarmth;
        uniform float uVibrance;

        float3 applyIphonePipeline(float3 srgb) {
            float3 safeIn = clamp(srgb, float3(0.0001), float3(1.0));
            float3 lin = pow(safeIn, float3(2.2));

            float3 cal = float3(
                dot(lin, float3(1.028, -0.022, -0.006)),
                dot(lin, float3(-0.014, 0.994,  0.020)),
                dot(lin, float3(-0.008, 0.026,  0.982))
            );

            float w = uWarmth * 0.075;
            cal.r *= (1.0 + w * 0.90);
            cal.g *= (1.0 + w * 0.16);
            cal.b *= (1.0 - w * 0.85);
            cal = clamp(cal, float3(0.0001), float3(1.0));

            float lum = clamp(dot(cal, float3(0.2126, 0.7152, 0.0722)), 0.0001, 1.0);

            float toePower = 1.03 - (uTone * 0.16);
            float x = clamp(pow(lum, toePower), 0.0001, 0.9999);
            float k = 1.05 - (uTone * 0.06);
            float num = pow(x, k);
            float den = num + pow(max(1.0 - x, 0.0001), k);
            float sCurve = num / max(den, 0.0001);
            float targetLum = mix(x, sCurve, 0.28);

            float3 toned = cal * (targetLum / lum);

            float maxC = max(toned.r, max(toned.g, toned.b));
            float minC = min(toned.r, min(toned.g, toned.b));
            float sat = (maxC - minC) / max(maxC, 0.0001);

            float skinMask = clamp((toned.r - toned.g) * 4.0, 0.0, 1.0) *
                             clamp((toned.g - toned.b) * 3.5, 0.0, 1.0) *
                             (1.0 - smoothstep(0.55, 0.85, sat));

            toned.g += skinMask * 0.012 * toned.r;

            float greenDom = max(0.0, toned.g - max(toned.r, toned.b));
            toned.g -= greenDom * 0.11;
            toned.r += greenDom * 0.035;

            float l2 = dot(toned, float3(0.2126, 0.7152, 0.0722));
            float vibBoost = uVibrance * (1.0 - sat) * (1.0 - skinMask * 0.72);
            toned = mix(float3(l2), toned, 1.0 + vibBoost);

            float hiRoll = smoothstep(0.82, 1.02, l2);
            toned = mix(toned, float3(l2), hiRoll * 0.22);

            return pow(clamp(toned, float3(0.0001), float3(1.0)), float3(0.454545));
        }

        half4 main(float2 fragCoord) {
            half4 src = content.eval(fragCoord);
            float3 graded = applyIphonePipeline(float3(src.rgb));
            return half4(half(graded.r), half(graded.g), half(graded.b), src.a);
        }
    """

    private var cachedRuntimeShaderObj: Any? = null

    fun buildComposeRenderEffect(params: ColorGradeParams): RenderEffect? {
        if (params.bypass || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return null
        }
        return runCatching {
            createAgslEffect(params)
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun createAgslEffect(params: ColorGradeParams): RenderEffect {
        val shader = (cachedRuntimeShaderObj as? RuntimeShader)
            ?: RuntimeShader(AGSL_IPHONE_VIEWFINDER_SHADER).also { cachedRuntimeShaderObj = it }
        shader.setFloatUniform("uTone", params.normalizedTone)
        shader.setFloatUniform("uWarmth", params.normalizedWarmth)
        shader.setFloatUniform("uVibrance", params.normalizedVibrance)
        return android.graphics.RenderEffect
            .createRuntimeShaderEffect(shader, "content")
            .asComposeRenderEffect()
    }

    private const val GL_VERTEX_SHADER = """
        attribute vec2 aPosition;
        varying vec2 vOutUv;
        void main() {
            vOutUv = (aPosition + 1.0) * 0.5;
            gl_Position = vec4(aPosition, 0.0, 1.0);
        }
    """

    private const val GL_FRAGMENT_SHADER = """
        precision highp float;
        varying vec2 vOutUv;
        uniform sampler2D uTexture;
        uniform vec2 uTexelSize;
        uniform float uRotationDeg;
        uniform float uMirror;
        uniform vec4 uCropRect;
        uniform float uTone;
        uniform float uWarmth;
        uniform float uVibrance;
        uniform float uBypass;

        vec2 mapSourceUv(vec2 uv) {
            vec2 cUv = vec2(
                uCropRect.x + uv.x * uCropRect.z,
                uCropRect.y + uv.y * uCropRect.w
            );
            if (uMirror > 0.5) {
                cUv.x = 1.0 - cUv.x;
            }
            if (abs(uRotationDeg - 90.0) < 1.0) {
                return vec2(cUv.y, 1.0 - cUv.x);
            } else if (abs(uRotationDeg - 180.0) < 1.0) {
                return vec2(1.0 - cUv.x, 1.0 - cUv.y);
            } else if (abs(uRotationDeg - 270.0) < 1.0) {
                return vec2(1.0 - cUv.y, cUv.x);
            }
            return cUv;
        }

        vec3 gradeIphone(vec3 srgb, vec3 localBlurSrgb) {
            if (uBypass > 0.5) return srgb;

            vec3 detail = clamp(srgb - localBlurSrgb, vec3(-0.05), vec3(0.05));
            vec3 crispSrgb = clamp(srgb + detail * 0.18, vec3(0.0001), vec3(1.0));

            vec3 lin = pow(crispSrgb, vec3(2.2));

            vec3 cal = vec3(
                dot(lin, float3(1.028, -0.022, -0.006)),
                dot(lin, float3(-0.014, 0.994,  0.020)),
                dot(lin, float3(-0.008, 0.026,  0.982))
            );

            float w = uWarmth * 0.075;
            cal.r *= (1.0 + w * 0.90);
            cal.g *= (1.0 + w * 0.16);
            cal.b *= (1.0 - w * 0.85);
            cal = clamp(cal, vec3(0.0001), vec3(1.0));

            float lum = clamp(dot(cal, vec3(0.2126, 0.7152, 0.0722)), 0.0001, 1.0);

            float toePower = 1.03 - (uTone * 0.16);
            float x = clamp(pow(lum, toePower), 0.0001, 0.9999);
            float k = 1.05 - (uTone * 0.06);
            float num = pow(x, k);
            float den = num + pow(max(1.0 - x, 0.0001), k);
            float sCurve = num / max(den, 0.0001);
            float targetLum = mix(x, sCurve, 0.28);

            vec3 toned = cal * (targetLum / lum);

            float maxC = max(toned.r, max(toned.g, toned.b));
            float minC = min(toned.r, min(toned.g, toned.b));
            float sat = (maxC - minC) / max(maxC, 0.0001);

            float skinMask = clamp((toned.r - toned.g) * 4.0, 0.0, 1.0) *
                             clamp((toned.g - toned.b) * 3.5, 0.0, 1.0) *
                             (1.0 - smoothstep(0.55, 0.85, sat));

            toned.g += skinMask * 0.012 * toned.r;

            float greenDom = max(0.0, toned.g - max(toned.r, toned.b));
            toned.g -= greenDom * 0.11;
            toned.r += greenDom * 0.035;

            float l2 = dot(toned, float3(0.2126, 0.7152, 0.0722));
            float vibBoost = uVibrance * (1.0 - sat) * (1.0 - skinMask * 0.72);
            toned = mix(float3(l2), toned, 1.0 + vibBoost);

            float hiRoll = smoothstep(0.82, 1.02, l2);
            toned = mix(toned, float3(l2), hiRoll * 0.22);

            return pow(clamp(toned, float3(0.0001), float3(1.0)), vec3(0.454545));
        }

        void main() {
            vec2 srcUv = mapSourceUv(vOutUv);
            vec4 center = texture2D(uTexture, srcUv);
            vec3 blur = (
                texture2D(uTexture, srcUv + vec2(uTexelSize.x, 0.0)).rgb +
                texture2D(uTexture, srcUv - vec2(uTexelSize.x, 0.0)).rgb +
                texture2D(uTexture, srcUv + vec2(0.0, uTexelSize.y)).rgb +
                texture2D(uTexture, srcUv - vec2(0.0, uTexelSize.y)).rgb
            ) * 0.25;
            vec3 outRgb = gradeIphone(center.rgb, blur);
            gl_FragColor = vec4(outRgb, 1.0);
        }
    """

    fun processAndSaveCapture(
        context: Context,
        jpegBytes: ByteArray?,
        fallbackRawBitmap: Bitmap?,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        aspect: CaptureAspect,
        params: ColorGradeParams,
        lensLabel: String
    ): Pair<Uri, Bitmap>? {
        val rawBitmap: Bitmap = decodeSafeBitmap(jpegBytes, fallbackRawBitmap) ?: return null

        val normRot = ((rotationDegrees % 360) + 360) % 360
        val uprightW = if (normRot == 90 || normRot == 270) rawBitmap.height else rawBitmap.width
        val uprightH = if (normRot == 90 || normRot == 270) rawBitmap.width else rawBitmap.height

        val cropRect = computeUprightCropUv(uprightW, uprightH, aspect)
        val outW = (uprightW * cropRect[2]).toInt().coerceAtLeast(16)
        val outH = (uprightH * cropRect[3]).toInt().coerceAtLeast(16)

        val gradedBitmap: Bitmap = renderOffscreenGpu(
            srcBitmap = rawBitmap,
            outW = outW,
            outH = outH,
            rotation = normRot,
            mirror = mirrorHorizontal,
            cropRect = cropRect,
            params = params
        ) ?: renderCpuCanvasFallback(
            srcBitmap = rawBitmap,
            outW = outW,
            outH = outH,
            rotation = normRot,
            mirror = mirrorHorizontal,
            cropRect = cropRect,
            params = params
        )

        if (gradedBitmap !== rawBitmap && !rawBitmap.isRecycled) {
            rawBitmap.recycle()
        }

        val thumbScale = 160f / min(gradedBitmap.width, gradedBitmap.height).coerceAtLeast(1)
        val thumbW = (gradedBitmap.width * thumbScale).toInt().coerceAtLeast(48)
        val thumbH = (gradedBitmap.height * thumbScale).toInt().coerceAtLeast(48)
        val thumbnail = Bitmap.createScaledBitmap(gradedBitmap, thumbW, thumbH, true)

        val finalW = gradedBitmap.width
        val finalH = gradedBitmap.height
        val tempFile = File(context.cacheDir, "irenocam_stage_${System.nanoTime()}.jpg")

        val savedUri = try {
            FileOutputStream(tempFile).use { fos ->
                gradedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                fos.flush()
            }
            if (!gradedBitmap.isRecycled) {
                gradedBitmap.recycle()
            }

            stampExifOnFile(
                targetFile = tempFile,
                originalJpeg = jpegBytes,
                width = finalW,
                height = finalH,
                style = params.style,
                lensLabel = lensLabel
            )

            publishFileToMediaStore(context, tempFile, finalW, finalH)
        } finally {
            if (!gradedBitmap.isRecycled) gradedBitmap.recycle()
            runCatching { tempFile.delete() }
        } ?: return null

        return Pair(savedUri, thumbnail)
    }

    private fun decodeSafeBitmap(jpegBytes: ByteArray?, fallbackRawBitmap: Bitmap?): Bitmap? {
        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var sample = 1
                while ((bounds.outWidth / sample) * (bounds.outHeight / sample) > 18_000_000) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = sample
                    inMutable = false
                }
                BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)?.let { return it }
            }
        }
        return fallbackRawBitmap
    }

    private fun renderCpuCanvasFallback(
        srcBitmap: Bitmap,
        outW: Int,
        outH: Int,
        rotation: Int,
        mirror: Boolean,
        cropRect: FloatArray,
        params: ColorGradeParams
    ): Bitmap {
        val matrix = Matrix()
        if (rotation != 0) {
            matrix.postRotate(rotation.toFloat())
        }
        if (mirror) {
            matrix.postScale(-1f, 1f)
        }
        val upright = Bitmap.createBitmap(
            srcBitmap, 0, 0, srcBitmap.width, srcBitmap.height, matrix, true
        )
        val cropX = (upright.width * cropRect[0]).toInt().coerceIn(0, (upright.width - 1).coerceAtLeast(0))
        val cropY = (upright.height * cropRect[1]).toInt().coerceIn(0, (upright.height - 1).coerceAtLeast(0))
        val cropW = outW.coerceAtMost(upright.width - cropX)
        val cropH = outH.coerceAtMost(upright.height - cropY)

        val out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        if (!params.bypass) {
            val w = params.normalizedWarmth * 0.06f
            val c = 1.03f - params.normalizedTone * 0.06f
            val t = (1f - c) * 128f
            val cm = ColorMatrix(
                floatArrayOf(
                    c * (1f + w), 0f, 0f, 0f, t,
                    0f, c * (1f + w * 0.15f), 0f, 0f, t,
                    0f, 0f, c * (1f - w * 0.85f), 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val satCm = ColorMatrix().apply { setSaturation(1f + params.normalizedVibrance * 0.5f) }
            cm.postConcat(satCm)
            paint.colorFilter = ColorMatrixColorFilter(cm)
        }

        canvas.drawBitmap(upright, -cropX.toFloat(), -cropY.toFloat(), paint)
        if (upright !== srcBitmap && !upright.isRecycled) {
            upright.recycle()
        }
        return out
    }

    private fun computeUprightCropUv(uprightW: Int, uprightH: Int, aspect: CaptureAspect): FloatArray {
        val isPortrait = uprightH >= uprightW
        val desiredRatio = if (isPortrait) {
            aspect.ratioHeightToWidth
        } else {
            1f / aspect.ratioHeightToWidth
        }
        val currentRatio = uprightH.toFloat() / uprightW.toFloat()

        return if (currentRatio > desiredRatio + 0.01f) {
            val scaleV = (desiredRatio / currentRatio).coerceIn(0.1f, 1f)
            val offsetV = (1f - scaleV) * 0.5f
            floatArrayOf(0f, offsetV, 1f, scaleV)
        } else if (currentRatio < desiredRatio - 0.01f) {
            val scaleU = (currentRatio / desiredRatio).coerceIn(0.1f, 1f)
            val offsetU = (1f - scaleU) * 0.5f
            floatArrayOf(offsetU, 0f, scaleU, 1f)
        } else {
            floatArrayOf(0f, 0f, 1f, 1f)
        }
    }

    private fun renderOffscreenGpu(
        srcBitmap: Bitmap,
        outW: Int,
        outH: Int,
        rotation: Int,
        mirror: Boolean,
        cropRect: FloatArray,
        params: ColorGradeParams
    ): Bitmap? {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        val texIds = IntArray(2)
        val fboIds = IntArray(1)
        var program = 0

        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] == 0
            ) return null
            val eglConfig = configs[0] ?: return null

            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

            val pbufferAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 16,
                EGL14.EGL_HEIGHT, 16,
                EGL14.EGL_NONE
            )
            surface = EGL14.eglCreatePbufferSurface(display, eglConfig, pbufferAttribs, 0)
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null

            val maxTex = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            val limit = if (maxTex[0] > 0) maxTex[0] else 8192
            val safeOutW = outW.coerceAtMost(limit)
            val safeOutH = outH.coerceAtMost(limit)

            GLES20.glGenTextures(2, texIds, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, srcBitmap, 0)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[1])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                safeOutW, safeOutH, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )

            GLES20.glGenFramebuffers(1, fboIds, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                texIds[1],
                0
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return null
            }

            val vShader = compileGlShader(GLES20.GL_VERTEX_SHADER, GL_VERTEX_SHADER)
            val fShader = compileGlShader(GLES20.GL_FRAGMENT_SHADER, GL_FRAGMENT_SHADER)
            if (vShader == 0 || fShader == 0) return null

            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vShader)
            GLES20.glAttachShader(program, fShader)
            GLES20.glLinkProgram(program)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
            GLES20.glDeleteShader(vShader)
            GLES20.glDeleteShader(fShader)
            if (linkStatus[0] == 0) return null

            GLES20.glViewport(0, 0, safeOutW, safeOutH)
            GLES20.glUseProgram(program)

            val quadCoords = floatArrayOf(
                -1f, -1f,
                 1f, -1f,
                -1f,  1f,
                 1f,  1f
            )
            val vertexBuf: FloatBuffer = ByteBuffer
                .allocateDirect(quadCoords.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(quadCoords)
                    position(0)
                }

            val aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)
            GLES20.glUniform2f(
                GLES20.glGetUniformLocation(program, "uTexelSize"),
                1f / srcBitmap.width.toFloat(),
                1f / srcBitmap.height.toFloat()
            )
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uRotationDeg"), rotation.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uMirror"), if (mirror) 1f else 0f)
            GLES20.glUniform4f(
                GLES20.glGetUniformLocation(program, "uCropRect"),
                cropRect[0], cropRect[1], cropRect[2], cropRect[3]
            )
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uTone"), params.normalizedTone)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uWarmth"), params.normalizedWarmth)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uVibrance"), params.normalizedVibrance)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uBypass"), if (params.bypass) 1f else 0f)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()

            val pixelBuf = ByteBuffer.allocateDirect(safeOutW * safeOutH * 4)
                .order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(
                0, 0, safeOutW, safeOutH,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuf
            )
            pixelBuf.rewind()

            val outBitmap = Bitmap.createBitmap(safeOutW, safeOutH, Bitmap.Config.ARGB_8888)
            outBitmap.copyPixelsFromBuffer(pixelBuf)
            outBitmap
        } catch (_: Throwable) {
            null
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    if (program != 0) GLES20.glDeleteProgram(program)
                    if (fboIds[0] != 0) GLES20.glDeleteFramebuffers(1, fboIds, 0)
                    if (texIds[0] != 0 || texIds[1] != 0) GLES20.glDeleteTextures(2, texIds, 0)
                    EGL14.eglMakeCurrent(
                        display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                    )
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
            }
        }
    }

    private fun compileGlShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun stampExifOnFile(
        targetFile: File,
        originalJpeg: ByteArray?,
        width: Int,
        height: Int,
        style: PhotographicStyle,
        lensLabel: String
    ) {
        runCatching {
            val dstExif = ExifInterface(targetFile)
            if (originalJpeg != null && originalJpeg.isNotEmpty()) {
                val srcExif = ExifInterface(ByteArrayInputStream(originalJpeg))
                val preservedTags = listOf(
                    ExifInterface.TAG_DATETIME,
                    ExifInterface.TAG_DATETIME_ORIGINAL,
                    ExifInterface.TAG_DATETIME_DIGITIZED,
                    ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
                    ExifInterface.TAG_EXPOSURE_TIME,
                    ExifInterface.TAG_F_NUMBER,
                    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                    ExifInterface.TAG_FOCAL_LENGTH,
                    ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                    ExifInterface.TAG_WHITE_BALANCE,
                    ExifInterface.TAG_FLASH,
                    ExifInterface.TAG_EXPOSURE_BIAS_VALUE
                )
                for (tag in preservedTags) {
                    srcExif.getAttribute(tag)?.let { dstExif.setAttribute(tag, it) }
                }
            } else {
                val exifNow = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
                dstExif.setAttribute(ExifInterface.TAG_DATETIME, exifNow)
                dstExif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifNow)
            }
            dstExif.setAttribute(ExifInterface.TAG_MAKE, "OPPO")
            dstExif.setAttribute(ExifInterface.TAG_MODEL, "Reno10 Pro+ 5G")
            dstExif.setAttribute(
                ExifInterface.TAG_SOFTWARE,
                "iRenoCam 1.1 (${style.title} · $lensLabel)"
            )
            dstExif.setAttribute(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL.toString()
            )
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, width.toString())
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, height.toString())
            dstExif.saveAttributes()
        }
    }

    private fun publishFileToMediaStore(
        context: Context,
        sourceFile: File,
        width: Int,
        height: Int
    ): Uri? {
        val nowMs = System.currentTimeMillis()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(nowMs))
        val displayName = "IMG_$timestamp.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.WIDTH, width)
            put(MediaStore.Images.Media.HEIGHT, height)
            put(MediaStore.Images.Media.DATE_ADDED, nowMs / 1000L)
            put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DCIM}/iRenoCam"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null

        return try {
            val outStream = resolver.openOutputStream(uri) ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            outStream.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                    put(MediaStore.Images.Media.SIZE, sourceFile.length())
                }
                resolver.update(uri, publishValues, null, null)
            }

            runCatching {
                resolver.query(
                    uri,
                    arrayOf(MediaStore.Images.Media.DATA),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val path = cursor.getString(0)
                        if (!path.isNullOrBlank()) {
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(path),
                                arrayOf("image/jpeg"),
                                null
                            )
                        }
                    }
                }
            }
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    fun loadLatestSavedPhoto(context: Context): Pair<Uri, Bitmap>? {
        return runCatching {
            val projection = arrayOf(MediaStore.Images.Media._ID)
            val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
            } else {
                null
            }
            val selectionArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf("%iRenoCam%")
            } else {
                null
            }
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val thumb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        context.contentResolver.loadThumbnail(contentUri, Size(160, 160), null)
                    } else {
                        null
                    }
                    if (thumb != null) Pair(contentUri, thumb) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }
}
