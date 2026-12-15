# iRenoCam — iPhone Color Science Camera for Oppo Reno 10 Pro+ 5G

A fast, zero-overheat native Kotlin + Jetpack Compose custom camera engineered specifically for the **Oppo Reno 10 Pro+ 5G (`CPH2525` · Snapdragon 8+ Gen 1 / Adreno 730)** that delivers **Apple iPhone Smart HDR & Photographic Styles color science** without ColorOS oversharpening, magenta/neon color casts, or thermal throttling.

## Download & Install

Grab the signed **`iRenoCam-v1.0.0.apk`** directly from [**Latest Releases**](../../releases/latest) and install it on your Oppo Reno 10 Pro+.

## Key Architecture

### 1. Adreno 730 GPU iPhone Color Pipeline (`IphoneColorEngine.kt`)
- **True Linear-Light Processing (Zero CPU Pixel Loops)**: Converts camera frames to linear light, applies an Oppo-to-Apple warm-neutral primary matrix, tames radioactive ColorOS foliage greens, protects warm skin hues (`R > G > B`) against over-saturation, and rolls off highlights smoothly using a filmic S-curve shoulder so skies and sunlit skin never clip harshly.
- **Live 30fps Display P3 Viewfinder (`RuntimeShader` AGSL)**: Runs natively inside the hardware-accelerated Compose `RenderNode` pipeline with `COLOR_MODE_WIDE_COLOR_GAMUT` enabled for the Reno 10 Pro+'s 10-bit 1.5K OLED panel.
- **Zero-Copy Offscreen `EGL14` OpenGL ES FBO Capture**: Rotates, crops (`4:3`, `16:9`, `1:1`), applies subtle halo-free micro-clarity, and color-grades full-resolution captures directly on the Adreno 730 GPU in milliseconds, saving straight to `DCIM/iRenoCam` with optical EXIF tags (`ISO`, `Shutter`, `f-number`, `Focal Length`) preserved.
- **5 Authentic iPhone Photographic Styles**: **Standard**, **Rich Contrast**, **Vibrant**, **Warm**, and **Cool**, complete with live **Tone** & **Warmth** sliders, `-0.25 EV` default highlight protection, and a press-and-hold **`HOLD RAW`** button to compare stock sensor output vs. iPhone processing live.

### 2. Oppo Reno 10 Pro+ Multi-Lens Hardware Mapping (`RenoCameraEngine.kt`)
- **`0.6x` Ultrawide** — Sony IMX355 8MP (`~16mm`, `f/2.2`)
- **`1x` Main** — Sony IMX890 50MP 1/1.56" with Hardware OIS (`~24mm`, `f/1.8`)
- **`2x` Portrait** — `48mm` optical-grade crop
- **`3x` Periscope** — OmniVision OV64B 64MP 1/2" Periscope Telephoto with Hardware OIS (`~71mm`, `f/2.5`)
- **`6x` Telephoto** — `142mm` Periscope zoom
- **Front `1x`** — Sony IMX709 32MP RGBW Selfie
- **`Camera2Interop` ISP Tuning**: Forces `EDGE_MODE_FAST`, `NOISE_REDUCTION_MODE_FAST`, `LENS_OPTICAL_STABILIZATION_MODE_ON`, and `CAPTURE_MODE_ZERO_SHUTTER_LAG` to bypass heavy vendor multi-frame bloat and halo sharpening.

### 3. Zero-Overheat Thermal Guardian (`ThermalGuardian`)
- **Live Thermistor + OS Thermal Governor**: Monitors `PowerManager.OnThermalStatusChangedListener` and battery temperature (`°C`), capping viewfinder `CONTROL_AE_TARGET_FPS_RANGE` to `[30, 30]` normally and throttling dynamically to `[24, 24]` above `39.2°C` or `[15, 15]` above `42.5°C`.
- **30-Second VCM / ISP Idle Standby**: Drops preview refresh to `15fps` after 30 seconds without touch so OIS/AF voice-coil motors cool down, waking to `30fps` instantaneously on touch.
- **Strict `ON_STOP` Hardware Teardown**: Immediately unbinds all camera streams and pure `#000000` OLED UI ensures zero background power draw.

## Local Build

```bash
gradle assembleRelease
```
