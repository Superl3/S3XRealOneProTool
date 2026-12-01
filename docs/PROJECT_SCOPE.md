# Eye Tools project scope — Aura direct

Eye Tools is a companion to the existing Samsung DeX desktop and apps. The hardware development and acceptance target is Galaxy S25 Edge (SM-S937N) with XREAL Aura (3318:043A) directly connected by USB-C. Existing features and regression tests are retained; other glasses and the Compute Puck are not acceptance targets for this work.

No independent XR scene, launcher, virtual display/desktop, or phone screen mirroring will be created. Camera discovery, transport and capture must not require an active DeX display. A TCP connection is not evidence of a usable sensor stream.

Physical electrochromic film controls are independent of the existing software overlay/automatic dimmer. No automated linkage or persistent hardware change on connect, disconnect, or process death. Hardware mutations require explicit user intent and a fresh query/readback; unknown commands are not transmitted.

Use a separate experimental branch and draft PR against experiment/aura-camera-alpha, never main. Existing local changes and recorded evidence must not be reset or overwritten. Report actual unit, Android build, and hardware results independently. Unverified hardware behavior remains experimental.

## Evidence boundary

* Base: 99d4a15f1b5aec414f019fef5cefe61083b5d22a.
* [PR #3 hardware observation](https://github.com/Superl3/S3XRealOneProTool/pull/3#issuecomment-7304464490): Galaxy S25 Edge direct Aura, NCM eth0 169.254.2.10 -> .2.1; ECM eth1 169.254.1.10 -> .1.1. RGB 52995 and SLAM 52997 accepted TCP with zero bytes in both runs. No decoded RGB.
* [Camera research head](https://github.com/Superl3/S3XRealOneProTool/tree/ef5c5297f4eb7a110516e036ffc315b8c31ec067): explicit Network + local IP bind, bounded probes. Separate workstream; do not merge or activate its camera experiments here.
* [Pocket XR public command descriptions](https://github.com/pocket-xr/pocket-xr/blob/main/core/src/main/kotlin/com/hayeco/flipspaces/core/spatial/GlassesDisplayCommands.kt) and [wire descriptions](https://github.com/pocket-xr/pocket-xr/blob/main/core/src/main/kotlin/com/hayeco/flipspaces/core/spatial/GlassesWire.kt): protocol facts only, independently implemented; no GPL source copied, linked or vendored.
