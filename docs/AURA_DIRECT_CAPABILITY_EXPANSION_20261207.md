# Aura direct capability expansion (2026-12-07)

Base: 777ffdd252a0d65b34508c0fb4e72be8cd1edb2f. Target: Galaxy S25 Edge + XREAL Aura direct USB-C with native Samsung DeX. No independent XR scene, virtual desktop, launcher, or mirroring implementation is introduced.

## Reference evidence (pinned)
- Pocket XR main reviewed at e8224dc01f70b8cf45636941afc0da56da18f7e9: GLASSES.md, 6DOF-PLAN.md, public documentation of native spatial anchoring and mode distinctions.
- Pocket XR v1.6.64 aec06cc4698ac5051ccaf4b2574174577ee9fe3a; v1.6.68 74e17952a4ba428a3c4c94243c96f8caa4190cfb; v1.6.69 019d616d8ba998edb5d3ff2d4f4c62e11f3a5120: black-screen fallback, MultiStar and restart reports, exit behavior.
- Pocket XR PR 221 head 50f24db8582eab6d8d7b6a8e0afaf7160860a65a: One-family Eye USB enable explicitly excludes Aura (disconnect on attempted enable). No corresponding Aura activation implemented. PR 222 head cc3e59f87e67eb48355cd0ab0fc5d7672ca5fed8: Flip7/Aura manual DeX size reset exposed 3840x1080 SBS; this is not S25 Edge proof. Issue 183 is an external-display launch issue and not evidence of general DeX per-app stereo rendering.
- Pocket XR Deck main c9710ca21b9dc69d8c69086fc2e33e243dcb4ea9: published RPC facts for stereo/ultrawide/anchor. No GPL implementation is copied, linked, bundled, or used as a dependency. Eye Tools remains Apache-2.0. Numeric protocol identifiers and wire facts are implemented independently on existing Eye Tools transport.
- Existing documents: PROJECT_SCOPE, AURA_UPSTREAM_REVIEW_20261202, AURA_DIRECT_RGB_RESEARCH_20261201, AURA_DIRECT_USABILITY_REVIEW_20261202, DEX_DISPLAY_TUNING_AND_CAPTIONS, MANUAL_DEX_ZONE_PICKER, OUTDOOR_FX_ALPHA. Preserve their constraints and existing One/Eye paths.

## Implemented, not hardware certified
- Hardware state distinguishes stereo, ultrawide and 2D using explicit getter replies, not Android resolution. The same 3840x1080 timing may represent two distinct hardware modes. Unknown/malformed/ambiguous data blocks writes. Existing camera/version wire format is preserved.
- User-initiated hardware screen via DeX tuning: separate TCP SW and user-reported OSD firmware, supported Android physical timings, Android metrics, USB generation, UVC VideoStreaming descriptor, IMU phase/rate and anchor status. NCM-only experimental writes default off. ECM is read-only.
- One mode mutation at a time. Wide-to-wide requires an explicit return to 2D. Wide output requires mode readback and physical timing observation followed by explicit optical confirmation; no automatic repeat of wide requests. Same-USB-generation, matching-wide-mode recovery can attempt 2D once. A changed generation, rejected reply, or uncertain state requires manual OSD recovery. This is a trial, not proof of output or guaranteed recovery. No firmware/EDID changes.
- Spatial Anchor is native physical stabilization, not host-visible 6DoF pose. Explicit anchor requests only; no XR compositor or app pose inference.
- Existing DexDisplayTrial, DexDisplayTuner, DexRecoveryJournal and ManualZoneTransaction are reused. Logical overrides remain distinct from physical mode. USB generation/physical mode ID/hardware epoch invalidate stale FOV state.
- Single-window anchor placement: 9 anchors plus Full, independent width/height percentages and optional 16:9 fit, no invented app minimum. The existing shell transaction verifies target identity and geometry, rolls back verified changes, and moves no other window. Legacy manual zone swapping/tile layout remains available. To arrange two windows, focus each in turn and apply separately.
- ZoneAudioPolicy is a pure desired-gain calculation (soft 70:30, hard 100:0, neutral for center/full/off/ambiguity), with tests. It is NOT an Android app-audio backend. No global balance change, interception, capture/replay, or duplicate audio. Android's public AudioTrack volume controls apply to a track the app owns; playback capture is restricted by app policy and does not by itself isolate/silence the original output. See https://developer.android.com/reference/android/media/AudioTrack and https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration. Future work: validate privileged Samsung per-UID/per-track capability and clean restoration, or leave unsupported. No actual panning option is exposed.
- ApplicationExitInfo summary, boot counter/elapsed comparison and bounded local USB/route/Shizuku event observations. Same boot does not prove a system-server restart; missing evidence is unknown. No raw exit traces, serials, credentials, or camera bytes in this new diagnostic screen.
- Aura legacy RGB START is no longer exposed in research UI. Existing regression path remains. No new camera activation or claim of decoded frames. UVC descriptor visibility and TCP reachability do not establish frames.

## Hardware acceptance / unresolved
- No S25 Edge + Aura device available via the dedicated Shubi ADB queue during implementation (only an emulator was enumerated). No APK installation, optical test, actual hardware control, firmware modification, or One Pro regression on device was performed.
- Check signing against the installed APK before any update. With target connected: record OSD firmware separately, inspect USB generation and readbacks, test repeated explicit 2D/UW/SBS transitions and recovery, verify optical left/right SBS using suitable content (native DeX alone is not stereoscopic), MultiStar and 60/90/120Hz/1200p exposure, and actual 6DoF spatial stability. Avoid unsupported writes.
- Existing air mouse IMU compensation is not host 6DoF; actual axis/time alignment, drift and latency still need measurement. Screen size, hardware brightness, electronic dimming, recenter and Sideview remain unverified and not newly exposed as working. Software FX remains separate.
- Mode-specific automatic DPI/FOV profiles, full optical SBS content verification, camera frames, per-app channel routing, and complete teardown/force-stop validation remain open.
- Exercise anchor placement for one/two windows with 16:9 on/off, Full, stale geometry, Shizuku loss, USB re-enumeration, original bounds recovery and old zone swaps. Confirm caption/system/input areas remain usable. Test One Pro + Eye and existing capture independently. Do not promote a descriptor, TCP ACK, or Android mode to real-hardware success.

## Local verification
- JDK 17, Gradle 8.14, Android SDK; testDebugUnitTest assembleDebug: BUILD SUCCESSFUL. 107 suites; 745 tests, 742 passed, 3 skipped, 0 failures, 0 errors. Initial Windows Gradle worker startup failed on inherited PATH quoting; rerun with process-local sanitized PATH passed. No machine settings changed.
- Debug APK SHA-256: ffaa9ffcf330c44da5d32752dcaee0b4e20ea16ddfa76affff10e72dea5fd1d0; signer certificate SHA-256: dee8e80a12db624063c399a96536bfde366ec0211c51d824479f480e2f38d678. Installed APK signing compatibility remains unverified.
- Full always uses the entire work area; Center at 100% width/height and 16:9 selects the largest aspect-constrained fit.

## Phase 2 continuation

See [click-first direct remote and optical control](AURA_DIRECT_PHASE2_CLICK_REMOTE_20261207.md) for the newer implementation, evidence boundaries and acceptance matrix. Historical results above apply only to the original baseline.
