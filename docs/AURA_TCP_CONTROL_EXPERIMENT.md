# Aura direct RGB control experiment — 2026-12-01

Scope: Galaxy S25 Edge (SM-S937N) + XREAL Aura (3318:043A) direct USB-C, wireless ADB. No puck or other glasses. Display FX and remote ergonomics are outside this test.

## Previous hardware evidence

Two passive runs connected to TCP 52995 and 52997 on both eth0 and eth1, 0 bytes on all four paths, LED off; Android reported external display ON (optical display not observed). UVC not enumerated. Passive probes must not be repeated as if they are activation.

## References and evidence limits

- [Screen-XREAL-1S camera findings](https://github.com/nikryden/Screen-XREAL-1S/blob/8fc1c79debe0e42d707930658146b925eeaad3c7/docs/findings/xreal-eye-camera.md): hardware 1S v2.1.0, video socket first, 52999 RGB START 0x2781/STOP 0x2782, 1a00 body, 2200 ACK, video 0x2785, ~2.34 MB in 3 s. An ACK alone is not a feed.
- [Android 1S Eye evaluation](https://github.com/SyameimaruKoa/XREAL-1S_Eye-Capture-android/blob/8d557d9b947cc3f13961196aa8ea20932e06ddde/docs/20261028-usb-camera-evaluation.md): explicit eth route, version request, RGB TCP 1280x720, 600 s/17,884 images decoded without FFmpeg errors. No license identified; no code copied. Do not use its live-mode or shell service.
- [xreal-linux control framing, section 13](https://github.com/kevindurb/xreal-linux/blob/241b0be3dc74900d0dc52ea06cf6b013c1a49087/docs/xreal-link-messages.md): control BE u16 command, BE u32 remaining length, BE u32 transaction id with high bit on requests, 18 00 getter, 1a 00 empty set. Responses echo command/transaction, unsolicited events may have no transaction. RGB plugin state 10116/0x2784 and config 10243/0x2803 are cross-model getter candidates; their Aura semantics are NOT established. Software 0x271d is a known cross-model read-only getter.
- [Pocket XR v1.4.7](https://github.com/pocket-xr/pocket-xr/releases/tag/v1.4.7): 16.1.04 removed phone UVC; no proof either way for separate TCP RGB activation.
- No source establishes these start/stop commands work on the current Aura. The experiment is explicitly opt-in, not a production feature or a firmware bypass. No LED suppression, arbitrary RPC, USB config writes, shell port, root, gRPC, or resolution/codec changes.

## Test steps

Build with the existing signer, preserving local 15fe146 fixture and any later test commits. Run testDebugUnitTest assembleDebug, install without data deletion. Confirm actual firmware in the OSD Other page, Android build, USB device, eth0/eth1 addresses; capture optical LED and DeX observation. Close competing glasses/camera applications. Use only your own camera and a nonprivate test scene.

Settings > Display > Aura direct camera research > TCP control / RGB start-stop experiment.

1. Select Read software version, choose one interface. Record exact version reply or failure. Repeat on the other interface if both are healthy. The software string may not be identical to OSD firmware; compare.
2. Optionally run Read RGB plugin state and Read RGB config separately, one interface at a time. They first revalidate software version, send one getter only, report status and size, not raw serial/calibration. Unknown values are not inferred as state; if a query destabilizes the device, stop and reconnect physically before further testing.
3. With camera known idle and other clients closed, select RGB START / capture / STOP, choose the working route and approve camera permission and explicit confirmation. A nonzero baseline aborts without mutations. The app opens 52995 before START, sends one START on 52999 and matches its reply, then reads at most 8 s or 12 MiB. Observe actual LED and optical scene before, during, after. Do not run on two routes concurrently.
4. STOP cleanup occurs if start was accepted or outcome uncertain, even on cancellation/pause; nonzero rejection does not send STOP. An unsynchronized control link is reopened once for STOP only on same device and route. No automated START retry or preemptive STOP. STOP ACK only proves reply; visually confirm camera idle. If STOP is unverified, disconnect Aura and note it. Process kill cannot guarantee cleanup. Do not intentionally force-kill while camera is running.
5. If a candidate is available, Export candidate HEVC to a local file. Inspect with ffprobe/ffmpeg, verify decoded frames match changing test scene and color, report actual width/height, codec, frame count and decoding errors. Packet arrival time / NAL counts are not FPS. Metadata offset 97 from 1S is preferred, alternative offsets logged, not automatically interpreted as Aura timestamps. Only contiguous complete candidate messages are retained; export may be partial. Keep private imagery out of GitHub.
6. If first route returns a well-defined result and camera idle, test the second once only if warranted. If START is rejected, stop the investigation on that firmware/route; do not guess alternative setters, do not change camera permissions or firmware. If START_ACK_NO_VIDEO, report exactly that, not camera absence. Check IMU, DeX, USB descriptors before/after and keep wireless ADB alive.

Log: adb logcat -v threadtime -s AuraRgbControl AuraNetworkCamera AndroidRuntime. Include exact TX command/id and matched reply body for status, ignored event ids, video bytes/messages/NALs/offsets, first bytes latency, cleanup verdict, physical LED observation. Report device/route changes, cancellation, version rejection, and code/build errors. Do not publish raw calibration or private images.

## Status

Author compiled the exact pure Kotlin control wire, evidence parser and RGB experiment sources with kotlinc. A standalone JVM harness passed 16 framing/response checks and all eight synthetic session test methods (using a local annotation stub, not the full Gradle/JUnit runner). Cases cover version gate, preexisting data, explicit rejection, ACK without frames, candidate extraction, lost reply cleanup, cancellation and device detach. Android UI/network lifecycle, full Gradle build and actual device behavior remain pending. Synthetic success does not establish camera availability. This is an extension of PR #3; do not change main, release APK or Outdoor FX. Test session reports results, not speculative feature development.
