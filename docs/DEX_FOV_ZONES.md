# Native DeX FOV Zones — measured minimum-size redesign

Branch: experiment/dex-fov-zones, PR #5. Base: experiment/aura-integrated.
Tested predecessor: 14807a57cc43951eab5221d1e9c0e42a0aee7670.
Target only Galaxy S25 Edge SM-S937N + XREAL Aura 3318:043a USB-C direct.
No virtual display, independent XR scene, mirroring, camera commands, firmware writes or automatic wallpaper/lens/dimming changes.

## Verified predecessor evidence (2026-12-01, user-supplied)

- Android exposes 1920x1080 at 60/90/120 Hz, density 240. No 1920x1200 mode.
- Work area [0,0][1920,1024], taskbar bottom inset 56. Measured caption 60 px (40 dp), confirmed by ReusableWindowDecorViewHost input frames.
- Six normal apps (Clock, Calendar, Notes, My Files, Reminder, Calculator) all clamped requested height 300 to 456 px (304 dp). Width 518 px was accepted; exact minimum width was not measured.
- Predecessor testDebugUnitTest 654 total including 3 skipped, zero failures; assembleDebug and data-preserving signed install passed.
- Six rail buttons, vector expand/contract, 10 cycles each portrait/landscape/right-hand mode, edge back gesture and cursor drag passed. Notification shade synthetic swipe inconclusive; physical test remains.
- Old two-window geometry verified. Old four-window plan requested 348 px upper slots, clamped to 456, and rolled back the first task. Six rows of combined minimum heights exceed work area. No stacking test was possible.
- Shizuku path maximize/restore verified but requested entire 1080 px and covered taskbar. Without Shizuku native caption maximize worked, restore not verified. Shizuku 13 started after app did not deliver binder until app restart.
- Detach/display-only disconnect changed display ID 22 -> 23 -> 24. Do not reuse stale task identities.

## New geometry

- Default height floor 456 px at density 240. Width planning floor 518 px is a conservative known accepted width, not a proven minimum. Both scale with external density; anchored size-expansion observations can raise persisted conservative floors for that density. No speculative probing or automatic reduction.
- Each side independently considers equal rows 1..min(3,floor(work.height/minHeight)); unoccupied slots allowed. Central clear width/height only govern the center column; top/bottom central slots qualify only when both min dimensions are met. Candidate selection prioritizes number of landscape visible slots, then side use, balance, portrait aspect quality, area and top/left deterministic tie breaks. Stable sorted task IDs; clicking a window does not alter assignment while task set is the same.
- At measured 1920x1024, max two 512 px rows per side. At center 20/30/46% side widths 768/672/518-519; capacity 4 for each mode and height 25/32/75%. At 65% side 336 < provisional width floor; capacity zero. Central bands cannot reach 456 within current center-height range (max 384 px), so the three modes can have the same actual slots on this device. Five/six windows rejected before any resize/focus. Wider/new modes are not assumed.
- At center 30%, four windows: L1 [0,0][672,512], R1 [1248,0][1920,512], L2 [0,452][672,1024], R2 [1248,452][1920,1024] with measured 60px overlap. Visible slots 672x512, ratio 1.31:1; lower request height 572. Two windows prefer upper left/right 672x512 instead of tall 672x1024. These are computed expectations, not new hardware evidence.
- All planned slots and outer bounds satisfy minima and reserve center, checked before mutations. INFEASIBLE_LAYOUT includes requested count, capacity and required min size. On unexpected clamp, retain previous originals, learn only anchored size increase, roll back the affected task if identity known, and stop. Prior moved windows can be explicitly restored; not an atomic transaction.
- Preview shows actual work area if available, otherwise reference 1920x1024, dynamic capacity, expected visible slot size/ratio, potential overlap request height and last queried count. Apply uses current real task count, not preview count. Settings stays open to show dispatch, preflight, actual asynchronous result or error. No extra persistent rail button.

## Interaction and correctness

Window tap: request full display bounds, recognize an exactly verified Samsung work-area clamp, and restore the previous task geometry after readback. Window hold: explicitly reapply the saved FOV layout; the first hold opens handset settings. Air tap toggles air mouse and Air hold recenters. Back tap sends Back; Back hold sends Home. Open FOV/DPI settings or the dedicated hold-to-close action through ⋯ → ⚙, or use the main DeX card. Same session can restore original geometry; no persistent task-id restore across disconnect, geometry change or process death.

Existing 106c578 caption guard already prohibited position taps on display-sized windows without decoration evidence. This is consistent with, but does not conclusively reproduce, the no-Shizuku restore failure. Do not remove the guard or blindly tap app content; new work-area-sized windows likewise require frame evidence after accessibility semantic action fails. Without Shizuku native caption maximize may still differ from work-area policy; exact fallback restore remains unsupported if no verified caption action. Shizuku binder absence is distinguished from permission denied; restart Eye Tools/its accessibility service process if server was started later and binder remains absent.

Use existing Shizuku am stack list, am task resize, and experimental am task focus bottom-to-top only for overlapping columns. Reread task/display identity and geometry before mutations, and verify exact final geometry and accessibility layers. A focus rejection triggers final geometry readback and BOUNDS_VERIFIED + Z_ORDER_UNAVAILABLE only if bounds really match. Z_ORDER_UNVERIFIED is distinct from verified layer ordering. Neither proves titlebar optical hiding. On generation/density/work changes stop scheduling commands. A command already issued before a disconnect cannot be undone retroactively; never claim absolute atomicity. No auto focus loop after ordinary taps.

## Next hardware acceptance (new head)

1. Preserve local work, signing and app data. Run testDebugUnitTest assembleDebug. Record exact head, APK hash, firmware, actual display and work metrics.
2. Settings via the main DeX card or ⋯ → ⚙: 30% width, 32% height, ALL_CENTER, overlap 60. Preview 2/3/4/5/6; then two and four real resizable tasks. Four should fit equal rows. Verify 5/6 and 65% stop at INFEASIBLE_LAYOUT before any resize/focus; compare before/after task dumps. Change modes and widths 20/30/46 and heights 25/32/75. Invalid inputs and actual-result UI.
3. Four windows: measure actual titlebar frames; click lower window, hold Maximize, compare exact positions, am task focus exit and accessibility layers, optical caption hiding and upper content. If focus fails, log command output and no stacking-success claim. Manual overlap only separately with explicit confirmation. Keep known 60 px default.
4. Short Window tap from a side slot requests [0,0][1920,1080] (unless measured top clipping is enabled); accept an exactly verified [0,0][1920,1024] system clamp, then verify exact prior-slot restore. FOV layout itself still reserves the taskbar. Also restore previous fullscreen if encountered. Settings restore original positions. Verify no-Shizuku no blind full-screen taps; test preexisting fallback separately if needed.
5. Shizuku stop/start after app, check missing-binder vs denied message and app restart recovery. Physical notification shade, both hands, portrait/landscape enlarge/contract. Do not use synthetic shade swipe alone as proof.
6. Disconnect/display changes during operations: report in-flight vs later commands separately, stale task IDs not reused across new display. Record display IDs, USB vs display-only detach.
7. Log DexFovZones, RemoteDexController, RemoteControllerOverlay, AndroidRuntime, am stack list, dumpsys display/input (redact private data); actual optical result.
 
## Automated coverage

FovZonesTest exercises the 180 requested geometry combinations, exact equal rows/overlap, aspect preference, dynamic capacity, conservative learning and work-area maximize. FovZoneRunnerTest simulates preflight zero mutations, four-window reorder and restore, clamp rollback, focus rejection and cancellation. These are synthetic tests, not hardware results. Report actual CI and real-device results separately.

## 2026-12-02 interaction correction

See docs/FOV_INTERACTION_REGRESSION.md and docs/WINDOW_READABILITY.md. Latest policy supersedes the V2 short-maximize work-area decision: short window-size requests full physical bounds, because the user reported non-full maximize; recognizes verified system work-area clamp. FOV still reserves the 56px taskbar. The current rail has three labeled Air / Back / Window controls. Close is a dedicated hold action in ⋯ → ⚙; Back hold is Home. No size/close/FOV action on cancelled touches. Ordinary harmless taps can use the existing narrow input-filter recovery. FOV settings launches in an isolated handset task. Target must be the top touchable application under the cursor; dock/desktop/system windows and ambiguous tasks fail closed. No positional caption guesses. No-Shizuku fallback is semantic-only. Obtain actual crash stack and perform live tests; CI is not hardware evidence.

## 2026-12-02 full usability review

See [the implemented usability review](AURA_DIRECT_USABILITY_REVIEW_20261202.md). Queued mutations revalidate the session immediately before dispatch; display replacement recreates the input session; same-size DPI/work-area changes invalidate prior bounds. The handset page preserves edits on rotation and keeps trial confirmation visible. Current CI and device evidence are documented separately.
