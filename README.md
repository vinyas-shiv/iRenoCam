# iRenoCam — Custom Natural Color Science Camera for Oppo Reno 10 Pro+ 5G

A fast, zero-overheat native Kotlin + Jetpack Compose + pure **Camera2** custom camera engineered specifically for the **Oppo Reno 10 Pro+ 5G (`CPH2521` / `PHU110` · Snapdragon 8+ Gen 1 / Adreno 730)** that delivers **natural filmic tone mapping & custom color science** without stock ColorOS oversharpening, neon color casts, or thermal throttling.

## Download & Install (v1.4.0)

Grab the signed **`iRenoCam-v1.4.0-aweme.apk`** directly from [**Latest Releases**](../../releases/latest) (compiled with `com.ss.android.ugc.aweme`, verified on Oppo Reno 10 Pro+ hardware to unlock all 6 Camera2 sensors `[0, 1, 2, 3, 4, 5]`).

## Verified Oppo Reno 10 Pro+ Camera2 HAL Topology (`idList=[0,1,2,3,4,5]`)

- **`ID 0` (`Wide+UW Main`)**: Dual-camera cluster `[ID 2 + ID 3]` (`0.60x..10.0x`) — drives **`0.6x`, `1x`, and `2x` with `0 ms` zero-reopen instant switching**
- **`ID 1` (`Front IMX709`)**: `3.23mm`, `f/2.40`, `3280x2464`
- **`ID 2` (`1x IMX890 Phys`)**: `5.59mm`, `f/1.80`, `4096x3072`, Hardware OIS
- **`ID 3` (`0.6x IMX355`)**: `1.68mm`, `f/2.20`, `3264x2448`
- **`ID 4` (`3x OV64B`)**: `13.30mm` (`71mm` eq.), `f/2.50`, `4096x3072`, Hardware OIS — drives **`3x` and `6x` with `0 ms` zero-reopen switching**
- **`ID 5` (`Wide+Tele Cluster`)**: Dual-camera telephoto cluster `[ID 2 + ID 4]`

## Key Architecture

### 1. Instant Zero-Lag Lens Switching (`RenoCameraEngine.kt` & `PeriscopeHalSupport.kt`)
- **`0 ms` Intra-Cluster Switching**: Keeps `0.6x`, `1x`, and `2x` inside the active `ID 0` capture session (`CONTROL_ZOOM_RATIO = 0.60f / 1.0f / 2.0f`) and keeps `3x` and `6x` inside the active `ID 4` Periscope session—zero camera close/reopen across 4 of the 5 stops.
- **Fast `ID 0 <-> ID 4` Hardware Handoff + Smooth GPU Blur Crossfade**: Pre-caches all `CameraCharacteristics` and `SCALER_STREAM_CONFIGURATION_MAP` sizes once at startup (zero Binder IPC on switch), uses direct single-transaction `CameraDevice.close()` -> immediate `onClosed()` reopen without `abortCaptures()` stalls, and crossfades a soft GPU blur frame during physical optical handoffs.

### 2. Strictly Bounded Zero-Overflow UI & Adreno 730 GPU Color Pipeline
- **Zero Off-Screen Overflow**: `BoxWithConstraints` strictly fits `4:3`, `16:9`, and `1:1` inside the viewport while `Sensors` and `Color Styles` float as translucent overlays without shifting the Top Bar or Shutter Deck.
- **Live Display P3 AGSL `RuntimeShader` & Offscreen `EGL14` FBO Capture**: Linear-light calibrated color matrix, natural skin-tone protection, normalized filmic highlight rolloff, **`HOLD RAW`** comparison, and 5 customizable **Color Styles** with Tone & Warmth controls.

## Local Build

```bash
gradle :app:assembleAwemeRelease
```
