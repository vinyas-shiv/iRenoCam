# iRenoCam — iPhone Color Science Camera for Oppo Reno 10 Pro+ 5G

A fast, zero-overheat native Kotlin + Jetpack Compose + pure **Camera2** custom camera engineered specifically for the **Oppo Reno 10 Pro+ 5G (`CPH2521` / `PHU110` · Snapdragon 8+ Gen 1 / Adreno 730)** that delivers **Apple iPhone Smart HDR & Photographic Styles color science** without ColorOS oversharpening, neon casts, or thermal throttling.

## Download & Install (v1.3.1)

Grab the signed **`iRenoCam-v1.3.1-aweme.apk`** directly from [**Latest Releases**](../../releases/latest) (compiled with `com.ss.android.ugc.aweme`, verified on Oppo Reno 10 Pro+ hardware to unlock all 6 Camera2 sensors `[0, 1, 2, 3, 4, 5]`).

## Verified Oppo Reno 10 Pro+ Camera2 HAL Topology (`idList=[0,1,2,3,4,5]`)

- **`ID 0` (`Logical Wide+UW Main`)**: Dual-camera cluster `[ID 2 + ID 3]` (`0.60x..10.0x`)
- **`ID 1` (`Front 32MP IMX709`)**: `3.23mm`, `f/2.40`, `3280x2464`
- **`ID 2` (`1x IMX890 Physical`)**: `5.59mm`, `f/1.80`, `4096x3072`, Hardware OIS
- **`ID 3` (`0.6x IMX355 Ultrawide`)**: `1.68mm`, `f/2.20`, `3264x2448`
- **`ID 4` (`3x OV64B Periscope`)**: `13.30mm` (`71mm` eq.), `f/2.50`, `4096x3072`, Hardware OIS (`pOf=5`)
- **`ID 5` (`Logical Wide+Periscope`)**: Dual-camera telephoto cluster `[ID 2 + ID 4]`

## Key Architecture

### 1. Non-Blocking `onClosed()` Dual-IFE Teardown & 4-Stage Periscope Engine (`RenoCameraEngine.kt` & `PeriscopeHalSupport.kt`)
- **Snapdragon 8+ Gen 1 Dual-IFE `onClosed()` Barrier**: Waits asynchronously for `CameraDevice.StateCallback.onClosed()` (+ 45ms CamX settle buffer and `CAMERA_IN_USE` / `MAX_CAMERAS_IN_USE` retry backoff) before opening the next lens so Dual-IFE logical clusters (`ID 0` / `ID 5`) never collide with physical sensors (`ID 3` / `ID 4`).
- **4-Stage `3x` / `6x` Periscope Waterfall**: Routes `3x`/`6x` directly to physical **`ID 4` (`13.30mm f/2.50` OV64B)** -> **`ID 5` + `setPhysicalCameraId("4")`** -> **`ID 5` (`Logical Wide+Periscope` cluster at `3.10x`/`6.0x`)** -> **`ID 0`** fallback, with live `CaptureResult.LENS_FOCAL_LENGTH` & `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` telemetry.

### 2. Adreno 730 GPU iPhone Color Pipeline (`IphoneColorEngine.kt`)
- **True Linear-Light Processing (Zero CPU Pixel Loops)**: Applies an Oppo-to-Apple warm-neutral primary matrix, tames oversaturated foliage greens, protects warm skin tones (`R > G > B`), and rolls off highlights smoothly using a normalized (`1.000` white point) filmic shoulder.
- **Live Display P3 Viewfinder (`RuntimeShader` AGSL) & Offscreen `EGL14` OpenGL ES FBO Capture**: Includes **`HOLD RAW`** live stock comparison and 5 iPhone **Photographic Styles** (**Standard**, **Rich Contrast**, **Vibrant**, **Warm**, **Cool**) + **Tone** & **Warmth** sliders.

## Local Build

```bash
gradle :app:assembleAwemeRelease
```
