<div align="center">

# GlassSuite

**iOS-style Liquid Glass & Native Android System Emojis for Instagram, WhatsApp, WhatsApp Business & X**

[![Android 13+](https://img.shields.io/badge/Android-13%2B%20(API%2033--35)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![libxposed API 102](https://img.shields.io/badge/libxposed-API%20102-6750A4?style=flat-square)](https://github.com/libxposed)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)

*Made By [@Aashu731](https://github.com/Aashu731)*

</div>

---

**GlassSuite** (`com.glasssuite.xposed`) is a lightweight, low-risk Android 13+ **LSPosed / Vector** module built on **`libxposed` API 102**. It combines an AGSL hardware-accelerated liquid glass rendering engine, `RenderThread` spring-physics navigation pill, and clean-room native system emojis into a single **Material 3 / Material You** companion app—with every feature independently toggleable and zero network or storage permissions.

---

## Features

### 1. Liquid Glass — Instagram (`com.instagram.android`)
- **AGSL Liquid Glass Capsule:** Real-time hardware-accelerated backdrop blur, color saturation, rounded-rect SDF lens refraction, subtle chromatic aberration, and specular rim highlights that auto-match Instagram's light and dark themes.
- **RenderThread Spring Pill & Scrubbing:** Smooth off-main-thread spring selection pill with rubber-band finger pull, haptic tab ticks, radial touch glow, and velocity stretch/squash.
- **Synchronized Video & Photo Blur:** Compositor `SurfaceControl` video blur scales directly with your Backdrop Blur setting—staying crystal-clear over videos when low/zero blur is selected.
- **Full-Screen Edge-to-Edge Reels:**
  - Extends both Reel video playback and scrolling Reel thumbnails full-screen into the status bar and punch-hole area (`Y = 0`) while keeping the `+ | Reels | Friends` header cleanly below the status bar and eliminating the top shade cutoff line.
  - Automatically detects Comments / bottom-sheet transitions so the playing video shrinks seamlessly into Instagram's rounded mini-card over a clean black background and smoothly expands back on close.
  - Lifts Reels captions, UFI buttons, and the playback scrubber cleanly above the floating dock.
  - Symmetrically aligns the Reels playback progress bar inside the floating glass bar with smooth rounded pill caps.
- **Tablet Side Rail & Fail-Safe Mode:** Supports vertical glass rails on wide screens and steps aside gracefully if expected views change.

### 2. Liquid Glass — WhatsApp & WhatsApp Business (`com.whatsapp`, `com.whatsapp.w4b`)
- **Shared Liquid Glass Engine:** Brings the exact same AGSL refraction capsule, `RenderThread` draggable spring pill, and shrink-on-scroll compaction to both official **WhatsApp** and **WhatsApp Business**.
- **Clean Icon-Only Dock:** Hides bottom tab text labels while preserving unread count badges (`46`), centering icons vertically with equal-width concentric selection pills (`R_pill = R_dock - inset`) so pill curvature matches the dock on every tab.
- **Unclipped Scroll Minimization & Dragging:** Keeps the minimized dock anchored cleanly at its resting baseline without bottom clipping, and bounds the inner pill strictly inside the capsule with concentric rim clearance during fast swipes.
- **Smart FAB Lifting:** Dynamically resolves view IDs against the active hooked package (`com.whatsapp` vs `com.whatsapp.w4b`) and lifts `fab`, `fabText`, and `extended_mini_fab` (Ask Meta AI) uniformly above the glass bar so buttons never overlap.

### 3. Native Android System Emojis — WhatsApp & WhatsApp Business (`com.whatsapp`, `com.whatsapp.w4b`)
- **Clean-Room OS-Level Rendering:** Replaces WhatsApp's bundled emoji sprites with your device's native Android system emoji font (e.g., `NotoColorEmoji` / custom Magisk/system emoji fonts like iOS emojis!) across chats, previews, and inputs without touching `emojis.oba` (keeping the built-in emoji picker 100% functional).
- **Single & Multi-Emoji Support (Crash-Free):**
  - Strips `ReplacementSpan` sprites only on verified pure emoji sequences (including ZWJ sequences, skin tones, regional indicator flags, keycap combos, and subdivision tags) while leaving inline UI badges and `\uFFFC` placeholders untouched.
  - Uses non-mutating `onDraw` rendering for static single/jumbo emojis (preventing outgoing send-animation crashes) sized cleanly above message timestamps.
- **Preserves Real WhatsApp Animated Emojis:** Automatically detects `Animatable` / Lottie single-emoji animations (such as `😡`, `❤️`, `😂`) so animated single emojis continue playing natively at normal size while non-animated single emojis render in your native Android system emoji font.

### 4. Liquid Glass — X (`com.twitter.android`)
- **AGSL Liquid Glass Dock & RenderThread Pill:** Transforms X's bottom navigation bar (`tabs` / `BottomNavigationView`) into a floating translucent refraction capsule with off-main-thread spring pill scrubbing, haptic ticks, and shrink-on-scroll.
- **Light, Dim & Lights Out Theme Support:** Automatically matches X's Light (`#FFFFFF`), Dim (`#15202B`), and Lights Out (`#000000` AMOLED) themes, removing top hairline dividers and underline indicators while keeping unread badges intact.
- **Compose `+` FAB Lifting:** Lifts X's floating Compose / Spaces / New DM action buttons cleanly above the glass capsule.

### 5. Material 3 / Material You Companion App (`Glass Studio`)
- **Multi-App Status Dashboard:** Displays live `libxposed` API 102 service status alongside detected installed versions of Instagram, WhatsApp, and WhatsApp Business.
- **Independent Feature Toggles:** Enable or disable each of the 3 mods independently via `RemotePreferences`, with one-tap **Restart Instagram** and **Restart WhatsApp** actions.
- **Per-App Glass Studio & Live Preview:** Tune capsule height, margins, blur, tint (dark & light), lens refraction, chromatic aberration, rim highlight, pill opacity/insets, touch stretch/glow, and shrink-on-scroll **separately for Instagram and WhatsApp**, with an interactive live preview for both apps in Dark and Light modes.
- **GitHub Update Notifications:** Automatically checks `Aashu731/GlassSuite` Releases in the companion app and notifies you via an in-app Material 3 update card and Android system notification when a new version is out.
- **Dynamic Theming:** Supports Android Monet wallpaper colors, custom HCT seed palettes, and AMOLED dark mode.

---

## Requirements

- **Android 13+** (`minSdk 33`, `targetSdk 35`)
- **LSPosed** or **Vector** supporting **`libxposed` API 102**
- Target apps (any combination):
  - Instagram (`com.instagram.android`)
  - WhatsApp (`com.whatsapp`)
  - WhatsApp Business (`com.whatsapp.w4b`)
  - X (`com.twitter.android`)

---

## Installation

1. Download the latest `app-release.apk` from **Releases** and install it.
2. Open **LSPosed / Vector Manager**, enable **GlassSuite**, and check the target apps you want in scope:
   - `com.instagram.android`
   - `com.whatsapp`
   - `com.whatsapp.w4b`
   - `com.twitter.android`
3. Open **GlassSuite**, toggle the features you want, customize the **Instagram** and **WhatsApp** profiles in **Glass Studio**, and tap **Restart Instagram** / **Restart WhatsApp**.

---

## Safety & Privacy by Design

- **Zero storage or accessibility permissions:** Hooked apps make zero network calls; `INTERNET` and `POST_NOTIFICATIONS` are used solely by the GlassSuite companion app to check `github.com/Aashu731/GlassSuite` for new release notifications.
- **Zero obfuscated internal hooks:** Uses no DexKit or host bytecode scanning—hooks only standard `android.*` framework classes (`Activity`, `View`, `ViewGroup`, `SurfaceView`, `ImageView`, `TextView`, `SpannableStringBuilder`, `SpannableString`, `StaticLayout.Builder`).
- **Crash-isolated:** Every hook entry and callback runs under `ExceptionMode.PROTECTIVE` and `runCatching` with diagnostics logged under `adb logcat -s GlassSuite`.
- **100% MIT / Apache-2.0 clean-room codebase:** Contains zero GPL-3.0 code.

---

## Building from Source

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

Release APK output: `app/build/outputs/apk/release/app-release.apk`

---

## Credits & Licenses

- **Author:** Made By [@Aashu731](https://github.com/Aashu731)
- **Primary Base:** Forked and refactored from [InstaGlass](https://github.com/maciasdav/InstaGlass) by **David Macias** (MIT License)
- **AGSL Shaders:** [Kyant0/backdrop](https://github.com/Kyant0/backdrop) (Apache-2.0 License)
- **WhatsApp Layout Reference:** [WhatsApp Glass](https://github.com/Xposed-Modules-Repo/io.github.sandip_mods.whatsappglass) adaptation notes by **Sandip Mods** (MIT License)
- **Hook Framework:** [libxposed API & Service 102](https://github.com/libxposed) (Apache-2.0 License)
