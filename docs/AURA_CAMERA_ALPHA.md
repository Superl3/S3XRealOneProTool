# Aura camera alpha — 2026-11-30

The app now has two experimental paths, not a claim of successful hardware capture.

## Evidence and compatibility

* [Pocket XR Eye camera test 0.2](https://github.com/pocket-xr/pocket-xr/releases/tag/eye-camera-test-0.2): author reports both HEVC and MJPEG with an Aura at ~30 fps on 30 November; host and firmware are not specified in that result. The separate test APK source is not identified in the public tree. Do not infer that direct USB works on every firmware.
* [Pocket XR USB camera provider](https://github.com/pocket-xr/pocket-xr/blob/80a52c6e2ba4f7ee4ff114b7381e40fc0466cfa3/app/src/main/kotlin/com/hayeco/flipspaces/hands/GlassesCameraProvider.kt): reports firmware 16.1.04 hides video on a phone, unlike 16.1.03. [Format tests](https://github.com/pocket-xr/pocket-xr/blob/80a52c6e2ba4f7ee4ff114b7381e40fc0466cfa3/core/src/test/kotlin/com/hayeco/flipspaces/core/uvc/GlassesFormatsTest.kt) show MJPEG format 1 and HEVC format 2 on an Aura, including portrait modes. The code here independently parses standard UVC descriptors and negotiates advertised modes; no GPL code is copied or linked into this Apache-2.0 app.
* [Pocket XR Windows](https://github.com/pocket-xr/pocket-xr-windows): Windows camera discovery/hand tracking does not establish direct Aura RGB capture. Network/IMU discovery is not video transport.
* [MultiSet Aura camera guide](https://multiset.ai/post/xreal-aura-camera-access-frames-intrinsics) and [sample](https://github.com/MultiSet-AI/multiset-android-sdk): Android XR exposes world camera 0 (BACK) on Google Aura/Android XR Puck. Their still-capture result does not establish sustained preview FPS; Camera2 preview must be tested separately.
* [Aura Control](https://github.com/NegiGao/aura-control) is primarily scrcpy/ADB projection. [Unbound Launcher](https://github.com/MarkPronkin/the-unbound-launcher) is a launcher/display/ADB bridge. Neither establishes a direct raw RGB feed for Eye Tools. No root, remote ADB, proprietary activation, or network streaming is added.

## Test on the puck (preferred for 1.16.1.04)

Install the experimental build on the puck, not the phone. Launch Eye Tools and tap Connect. Allow CAMERA permission. The dedicated Aura RGB screen uses Camera2 and shows actual TextureView updates per second. Close releases the camera; retry handles a busy device. The view is foreground only, no recording, IMU stabilization, hand tracking, or background capture on this path yet. Other camera clients may contend. No handset camera fallback.

## Test on a phone (direct USB)

Connect Aura, open Eye Tools, tap Connect, allow Camera and USB permissions. Device 3318:043A takes an independent UVC path only if VideoStreaming is actually enumerated. Use the existing recording/preview pipeline if real HEVC/MJPEG frames arrive. No One Pro USB config is sent to Aura; no guessed format fallback. The alpha supports landscape bulk IN alternate 0 only; isochronous and USB activation when hidden are out of scope. The existing bulk assembler/decoder may still need adaptation to actual Aura traces. One Pro's existing path remains unchanged.

## Acceptance / evidence

* Build with JDK 17, SDK 35: from xreal-hand-mouse run ./gradlew testDebugUnitTest assembleDebug.
* Puck: record host model, firmware, selected Camera2 ID, advertised size, real displayed fps, 60 s continuous visible frames, retry after another camera app, pause/close/reopen; verify Android permission denial and no background capture.
* Direct: record enumeration, UVC format/interval, probe/commit and first real frame; verify MJPEG and HEVC separately and an actual 60 s saved recording, then disconnect/reconnect. If no UVC, report that as blocked (not PASS).
* Regression: One Pro + Eye live preview, photo, 60 s recording, recovery, disconnect, and no change to the established HID activation.
* No hardware or Android build validation has been performed in this change. Keep as draft until confirmed; do not replace the existing signed release APK.

Use local adb logcat -s UvcCameraHelper GlassesConnection EyeCaptureService AndroidRuntime when diagnosing; share logs only after checking for private information.
