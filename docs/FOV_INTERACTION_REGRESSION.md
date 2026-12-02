# FOV interaction regression / user report 2026-12-02

User reports unclear icons, long hold closes Eye Tools, incorrect maximize and FOV behavior. Actual crash stack and installed revision not obtained; Windows connector unavailable. Previous CI f3a9a71 passed JVM tests and build, not physical UI. Do not call crash fixed.

- Six labelled vector rail controls; close only by dedicated long hold. Back no longer closes apps. Rail long actions commit after real UP; CANCEL never dispatches.
- FOV settings gets distinct handset task affinity to avoid moving the main app task between displays. Hypothesis-based hardening, not confirmed crash cause.
- Cursor-in-app targeting; no desktop/dock fallback, no ambiguous task match or guessed caption coordinate for explicit maximize/close. No-Shizuku semantic caption fallback may be unavailable. Full resize target again uses prior hardware-tested full display, recognizes work-area clamp, preserves previous geometry; FOV still uses measured work area. Not Android immersive fullscreen.
- Log focus exit/output and final layers. Layout algorithm from f3a9a71 unchanged pending real evidence. No new shell command guessed.
- UI listener failure logged and isolated from runner. Logs: AndroidRuntime, RemoteControllerOverlay, RemoteDexController, DexFovZones.
- Must verify physical long press, cancel, handset-only settings, no unintended close, actual full/restore bounds, FOV four-window stacking, app remains alive, all six buttons and icons. Obtain crash buffer immediately if it reproduces.
