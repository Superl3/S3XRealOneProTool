# Outdoor FX alpha — Galaxy S25 Edge + Aura direct USB

This is a stacked branch from the tested remote fixes, not a global nonlinear DeX shader injection. Only Aura VID/PID 3318:043A is in scope. Test on SM-S937N / Android 17 with Aura connected directly, no other glasses or puck. The local hardware test commit 15fe146 is not in the remote; preserve/cherry-pick its USB regression fixture locally.

## Two explicitly different paths

1. **DeX Black Lift**: reuses the existing non-touchable external CursorOverlay dim layer with a white affine blend. `out=(1-lift)*in+lift` conceptually (actual compositor color space can differ). Works on the current external screen if the overlay is attached. Whites are not made brighter than their original maximum. Gamma, gain, contrast and saturation do NOT apply to this path. Enable accessibility; open Settings > Display > Outdoor Vision FX. Quick tile toggles this path only.
2. **GPU shader mirror**: consented MediaProjection of the default handset screen (not display 9), private capture virtual display, SurfaceTexture external OES texture, GLES fragment shader, full-size Presentation on the selected physical DeX display. No CPU pixel readback, codec, network, or stored recording. Play/control the video on the phone. Existing DeX tasks remain underneath, not transformed in place. If Samsung refuses the presentation or capture, record BLOCKED, do not modify system permissions or disable capture protection. SDR code-value math only; HDR and protected video are not supported. No automatic shader start, no projection token reuse. Stop on user request, system revocation or disconnect. The shader and direct lift suspend auto-dim without altering its saved setting; after stopping the prior settings resume.

## Test only the specified device pairing

1. Build `testDebugUnitTest assembleDebug` with existing signing. Preserve the local 15fe146 fixture. Confirm branch head, device, firmware, USB and display ID.
2. Existing DeX: display grayscale test bars and a dark non-protected video. Enable lift 0.0, 0.10, 0.20, 0.40. Check external pixels/optical visibility, unchanged handset, taps/drag/back/home, tile long press, disabling and dim restoration. A screenshot may omit an overlay; use optical confirmation when possible. Do not call it a gamma shader.
3. On phone display 0, open settings, start GPU shader mirror and accept Android consent. Open a non-protected video on the phone. Verify output is on Aura, source isn't recursively capturing the presentation, identity preset, gamma up/down, lift, gain, contrast, saturation, aspect ratio and phone rotation. Use a known grayscale/color test pattern and reference CPU transform. Test actual video for 60 s. Log consumed texture updates/s, output refresh and optical latency separately; don't equate them. Capture does not change audio routing.
4. Stop via notification, system sharing chip and app. Disconnect while active; verify no orphan presentation, virtual display, capture notification or dim suppression. Reconnect only through explicit consent. Confirm other apps and secure capture restrictions remain unchanged. If notification denied, use app stop or system chip.
5. Test existing remote one-hand layout, shade and dimming in the same pairing. Do not test other glasses or the puck. Do not alter main, signed release or existing Aura camera path.

## Known limits / next development

- Existing arbitrary DeX apps are only affected by the affine overlay. Nonlinear global compositor injection not established. Investigate read-only SurfaceFlinger per-display color transform capabilities; no blind Binder transaction IDs, root, secure-setting modification or changes to existing display resolution.
- Android/One UI may change capture/display selection, Presentation stacking, HDR mapping and overlay composition. No physical peak-brightness increase. No CAS/LUT/adaptive histogram yet.
- Full Android build and real device not verified by the author. Tests in FxSettingsTest are authored CPU reference cases; the GL pipeline needs actual Android execution. Use logs OutdoorFx / OutdoorFxGL and compare with CursorOverlay.
- API references: https://developer.android.com/media/grow/media-projection ; https://developer.android.com/reference/android/graphics/SurfaceTexture
