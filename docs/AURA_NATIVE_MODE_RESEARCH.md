# Aura direct camera: post-rejection investigation

Scope is Galaxy S25 Edge SM-S937N + Aura 3318:043A direct USB-C only. Wireless ADB. No puck, other glasses, display FX or mirroring.

## Hardware evidence from b25a312 (2026-12-01, user-provided)

- eth0 (169.254.2.10 -> 169.254.2.1), eth1 (169.254.1.10 -> 169.254.1.1): TCP 52995, 52997, 52999 connected on both. Previous passive runs: zero bytes on both video ports.
- Matched 0x271D software version: 1.9.0.20260924214610 on both. This is not established to be the OSD firmware version.
- RGB plugin getter 0x2784 on eth0: number=1, no status field; semantics unknown. RGB_CONFIG 0x2803: status=4999, no data.
- START 0x2781 on both: 22 02 08 01, status=1, matched tx; 58 and 53 ms. Explicit rejection, no STOP. LED off throughout eth0; eth1 LED during/after not observed. No post-START video read. No re-enumeration observed. Android display ON is not an optical confirmation.
- Full Gradle test/build passed per report (632 passed, 3 skipped); installed with existing signer and data. Local 15fe146 USB fixture location unconfirmed.

## Why this change

Do not repeat a rejected START or guess CREATE/INIT parameters or error meanings. The 1S START sequence was hardware-verified on software 2.1.0, not this Aura. Public SDK camera APIs have a creation/configuration sequence, but this is not evidence that Aura exposes those operations on the TCP channel. Pocket XR documents loss of phone UVC in Aura 16.1.04. Official XREAL external-display instructions do not establish RGB support.

Pocket XR documents two specific observed Aura capabilities (2026-11-10): factory calibration (10015/0x271f) describing one color sensor and two grayscale sensors; its own native 6DoF Spatial Anchor uses onboard tracking cameras. The read-only getter 10404/0x28a4 is used to read Spatial Anchor. Source:
- https://github.com/pocket-xr/pocket-xr/blob/89a1a3712bbf4a1f6c910dca27e08634ff71697d/docs/6DOF-PLAN.md
- https://github.com/pocket-xr/pocket-xr/blob/89a1a3712bbf4a1f6c910dca27e08634ff71697d/core/src/main/kotlin/com/hayeco/flipspaces/core/spatial/GlassesDisplayCommands.kt
- https://tutorials.xreal.com/docs/aura/using-aura/use-external-display/

Pocket XR also reports an early large calibration read could stall the IMU (1.6.40). Do not read calibration automatically, repeat it, or read immediately at attach. A successful factory calibration reply describes hardware, not runtime access. Native 6DoF is not proof that any image is delivered to the phone.

## Test procedure

Use current PR #3 head, preserve local test work, build testDebugUnitTest assembleDebug, install without data deletion. Record full firmware from Other in glasses OSD, Android build, physical DeX and IMU function, LED. Close competing clients. Choose eth0 only for the primary test; both routes already behaved identically.

Settings > Display > Aura direct camera research > TCP control / RGB start-stop experiment:

1. After normal stable IMU operation, select Read factory camera inventory once, accept warning. Record 0x271f status, JSON byte count and aggregate camera device entries. If the read stalls tracking, disconnect and stop; do not retry. Do not export raw calibration/serial. If shape unknown report it as unknown.
2. In glasses OSD, manually select normal Follow/Spatial Anchor OFF in 2D. Select Observe current native OSD mode (no START), CAMERA permission, eth0. The app requests version, reads 10404 and samples 52995 and 52997 with independent readers for one shared 8 s window (plus socket read timeout) / 12 MiB per port. A connection failure or early EOF with no data is partial, not a complete silent window. No control setters, START or STOP. Record actual OSD, getter, LED, bytes, message IDs, 0x2748 lengths and 0x2785 HEVC clues.
3. If offered by the Aura's own OSD, manually set 2D Anchor / Spatial Anchor ON and confirm tracking physically by small safe head translation. Repeat the same observation once. Do not send a command to change mode. Restore original OSD setting afterward. If menu does not provide a working native 6DoF option, record BLOCKED, do not guess.
4. If any bytes arrive, export the local evidence ZIP explicitly. It contains raw bounded prefixes (2 MiB per port, may end mid-frame), a redacted summary, and HEVC candidate if available. Verify actual decoding and color/scene independently. The 0x2748 message alone does not prove an Aura grayscale frame; no layout assumed. No images or identifiers published to GitHub.
5. Logcat -s AuraRgbControl AuraNetworkCamera AndroidRuntime; capture before/after USB descriptor and route status, actual LED, IMU, DeX. If no data in either native mode, conclude no observed host-visible native stream under tested conditions, not that the camera is absent. Do not repeat START 0x2781, try unknown setters, shell, gRPC payloads, firmware modification, or LED changes.

No further active activation logic is added. The legacy trial remains for controlled regression only. Full Android build and physical behavior of this change are pending. Synthetic tests exercise framing, export and no-output writes; they are not camera evidence.
