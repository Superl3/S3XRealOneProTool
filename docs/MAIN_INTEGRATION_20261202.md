# Main branch integration — 2026-12-02 KST

## Ancestry and contents

- Previous main: `60ede129b7baa77a948a87fa2e01ca471ec9b13b`.
- Eye Tools integration parent: `a3ff59664e34ac77e8d17e9f3cbeb1e0771ccf90` (manual DeX Zone picker).
- Focus Rally XR integration parent: `d6b65af54a40f5fb40f6b5fb38577a07b8874a8a` (separate experimental game).
- All other inspected branch heads are already ancestors of the Eye Tools parent: runner, aura-camera-alpha, aura-hardware-control, aura-integrated, aura-network-camera, aura-upstream-review-20261202, dex-fov-zones, outdoor-display-fx. No older branch is reapplied over newer fixes.
- Focus Rally XR diverged from previous main, with 12 added paths including its CI. The 11 application paths are added unchanged by blob SHA and its workflow is adapted for main. No path collision.
- Existing branches and release APKs are retained; both parents remain in Git history. No force push.

## Build and verification

- Enable main push/PR CI for Eye Tools and main push CI for Focus Rally XR.
- Focus Rally XR run 46824813824 passed JS tests and syntax check but failed at android-actions/setup-android: SDK manager could not find obsolete package 'tools'. Reuse the Eye Tools SDK 35 verification/installation step instead.
- The last confirmed Eye Tools green CI before this integration was 179c97a (run 46803663520). Later manual Zone and USB changes require fresh CI; no hardware success is claimed.
- Focus Rally XR is a standalone Gradle project, not part of Eye Tools or the DeX display pipeline. CI outputs separate APKs.
