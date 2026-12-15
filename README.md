# iRenoCam — iPhone Color Science Camera for Oppo Reno 10 Pro+ 5G

A fast, zero-overheat native Kotlin + Jetpack Compose + pure **Camera2** custom camera engineered specifically for the **Oppo Reno 10 Pro+ 5G (`CPH2521` / `PHU110` · Snapdragon 8+ Gen 1 / Adreno 730)** that delivers **Apple iPhone Smart HDR & Photographic Styles color science** without ColorOS oversharpening, neon casts, or thermal throttling.

## Download & Install (v1.3.0)

Grab one of the signed **v1.3.0** release APKs from [**Latest Releases**](../../releases/latest):

1. **`iRenoCam-v1.3.0-aweme.apk` (Recommended Primary for Oppo ColorOS)** — Compiled with `com.ss.android.ugc.aweme` to unlock ColorOS's hidden auxiliary 64MP `OV64B` 3x Periscope & 8MP `IMX355` 0.6x Ultrawide Camera2 IDs.
2. **`iRenoCam-v1.3.0-meitu.apk` (Secondary ColorOS Telephoto Whitelist)** — Compiled with `com.meitu.meiyancamera` (can be installed side-by-side with `aweme`).
3. **`iRenoCam-v1.3.0-snapcam.apk` (Qualcomm Snapdragon Whitelist)** — Compiled with `org.codeaurora.snapcam`.

## Key Architecture

### 1. Pure Native `Camera2` Engine & ColorOS OV64B 3x Periscope Unlock (`RenoCameraEngine.kt` & `PeriscopeHalSupport.kt`)
- **Expanded `0..120` Hardware ID & `physicalCameraIds` Probe**: Bypasses `CameraX` filtering and probes all direct and logical physical Camera2 IDs to fingerprint the **50MP Sony IMX890 (`1x`, `f/1.8`, OIS)**, **64MP OmniVision OV64B (`3x` Periscope, `~71mm`, `f/2.5`, OIS, `4624x3472` binned)**, **8MP Sony IMX355 (`0.6x` Ultrawide, `f/2.2`)**, and **32MP Sony IMX709 Front**.
- **ColorOS OV64B `YUV_420_888` / `HEIC` Stream Fix Ladder**: ColorOS's auxiliary `OV64B` HAL rejects `ImageFormat.JPEG` (`HAL_PIXEL_FORMAT_BLOB`) capture sessions. `iRenoCam v1.3.0` bypasses `BLOB` on auxiliary lenses and steps automatically through `YUV 16MP (4624x3472)` -> `HEIC 16MP` -> `YUV Medium` -> `Single-Stream Viewfinder Direct` on the **same physical periscope sensor** (with post-`onOpened` HAL error recovery and a 1.45s silent buffer-stall watchdog).
- **Live Hardware Sensor & Stream Inspector**: Tap the top-left `Sensors` pill in the viewfinder to switch directly to any discovered Camera2 ID, override the stream format (`YUV 16M`, `HEIC 16M`, `YUV Med`, `1-Stream`), or tap **`Copy Diag`** to copy the full Camera2 HAL table.

### 2. Adreno 730 GPU iPhone Color Pipeline (`IphoneColorEngine.kt`)
- **True Linear-Light Processing (Zero CPU Pixel Loops)**: Converts frames to linear light, applies an Oppo-to-Apple warm-neutral primary matrix, tames oversaturated ColorOS foliage greens, protects warm skin tones (`R > G > B`), and rolls off highlights smoothly using a normalized (`1.000` white point) filmic shoulder.
- **Live Display P3 Viewfinder (`RuntimeShader` AGSL) & Offscreen `EGL14` OpenGL ES FBO Capture**: Runs natively on the Adreno 730 GPU with a press-and-hold **`HOLD RAW`** comparison toggle and 5 iPhone **Photographic Styles** (**Standard**, **Rich Contrast**, **Vibrant**, **Warm**, **Cool**) + live **Tone** & **Warmth** sliders.

### 3. Automatic Exposure & Zero-Overheat Thermal Guardian
- **True Continuous Auto-Exposure**: Uses variable `[min..30]` `CONTROL_AE_TARGET_FPS_RANGE` so shutter speed adapts naturally indoors and at dusk, with tap-to-focus/meter and an on-demand `AUTO` EV slider.
- **Strict `ON_STOP` Hardware Teardown & Live `°C` Thermal Monitor**: Releases all Camera2 sessions immediately when backgrounded for zero idle battery drain.

## Local Build

```bash
gradle :app:assembleAwemeRelease :app:assembleMeituRelease :app:assembleSnapcamRelease
```
