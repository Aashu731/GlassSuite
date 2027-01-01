# Changelog

## 1.1.0

- **Liquid Glass Dock for X (`com.twitter.android`):** Added full AGSL liquid-glass bottom navigation dock, `RenderThread` draggable spring pill, shrink-on-scroll, automatic Light / Dim (`#15202B`) / Lights Out (`#000000`) theme matching, top divider & `TabLayout` indicator cleanup, and automatic Compose `+` FAB lifting (`XIds`, `XTabBar`, `XFabLifter`, `XGlassHook`).
- **X Companion App Integration:** Added **X** version detection & launch shortcut in the Status Card, independent **Liquid Glass — X** switch + **Restart X** button, and a dedicated **X** tuning profile & live timeline preview inside **Glass Studio**.

## 1.0.1

- **Fixed 4-Ad 2×2 Grid Reel Lag:** Added O(1) multi-video ad grid detection in `ReelsLift`, off-capsule subtree culling & frame-rate throttling in `CapsuleDrawable` fallback draws, and single-surface compositor blur capping in `VideoBlur` so scrolling past 4-tile video ad grids stays locked at 120 FPS.
- **Fixed Reels `+ | Reels | Friends` Top Header Visibility:** Restricted top gradient scrim suppression strictly inside `clips_viewer_view_pager` with cached pure-gradient checks so the Reels top header bar never disappears after scrolling between Reels.
- **GitHub Update Notifications:** Connected the companion app to [`Aashu731/GlassSuite`](https://github.com/Aashu731/GlassSuite) with automatic GitHub Release update checks, an in-app Material 3 update banner, system tray notifications, and direct repository/release shortcuts.

## 1.0.0

Initial **GlassSuite** (`com.glasssuite.xposed`) release refactored from InstaGlass 1.0.5 onto `libxposed` API 102:
- Extracted shared `core/glass/` AGSL capsule, `RenderThread` spring pill, and adaptive tab-width engine.
- Added independently toggleable **Liquid Glass — Instagram**, **Liquid Glass — WhatsApp & WhatsApp Business**, and clean-room **Native Android System Emojis — WhatsApp & WhatsApp Business**.
- Rebuilt companion app in pure **Material 3 / Material You** with multi-app status detection, instant app restart buttons, and dual Instagram / WhatsApp live glass preview.
