# Focus Rally XR — v0.1 experimental game

Independent, offline Android visual-perception game inspired by publicly described research; **not a treatment, eye examination, diagnostic tool, or clinical replication**. No user data leaves the app, no permissions, no account, no Eye Tools hardware changes.

## Play

1. If there is new or unexplained loss of vision, get an eye examination before experimenting. Sudden loss, flashes, a curtain in vision, or significant eye pain warrants urgent evaluation. Use usual prescribed correction; do not remove it to force yourself to focus. Sit safely, stop immediately for eyestrain, headache, diplopia, nausea, or worsening blur.
2. Install the debug APK, connect glasses, launch **Focus Rally XR** from DeX and maximize/fullscreen. The Android app has a distinct application ID and does not replace Eye Tools. Alternatively open app/src/main/assets/index.html in a desktop browser (keep the adjacent JS files).
3. Start in 2D. A large Landolt-C target approaches in perspective. Identify its opening using arrow keys, WASD, Bluetooth D-pad, or on-screen directional buttons. Correct answers send it away and alternate sides. Wrong answers do not penalize score; targets time out without forcing harder viewing. A 120-second active-game cap with a 20-second rest at 60 seconds is an engineering comfort limit, NOT a medical prescription or established treatment dose.
4. Optional experimental Half SBS (16:9 packed frame) or Full SBS (32:9 frame). **Manually** select the matching hardware 3D setting only if available, and maximize. Confirm a comfortable single image on the calibration screen. Small horizontal disparity is OFF by default; opt in and stop immediately for discomfort. If two images appear, stop and restore the glasses' normal display mode. The software cannot change glasses mode, optics, IPD, accommodation, dimming, or focal distance. Full SBS requires a suitable actual display mode; letterboxing does not guarantee correct packing. Aura direct-to-phone compatibility is unverified. No head tracking, OpenXR runtime, eye tracking, or true varifocal optics. This is a front-facing stereoscopic mini-game, not a tracked room-scale VR application.
5. At rest the app uses a mostly black screen. If the glasses are transmissive, look comfortably away or take them off; the app cannot guarantee optical transparency. Return to play only by explicit choice. Scores are visual game performance, not visual acuity, and are kept only in memory.

## Build / test

JDK 17, Android SDK platform 35, Gradle 8.9 (no wrapper binary included):

    cd focus-rally-xr
    node --test tests/engine.test.cjs
    node --check app/src/main/assets/game.js
    gradle --no-daemon :app:assembleDebug

Output: app/build/outputs/apk/debug/app-debug.apk. Debug APK is for personal experiments, not distribution. Game and UI are original implementations. No dependencies beyond Android build tools; JS assets work offline.

## Device acceptance (not yet performed)
- Galaxy S25 Edge + Aura direct, DeX fullscreen 2D, arrows/touch/BT D-pad, resume and stop.
- Confirm actual output dimensions and hardware SBS support; only if single comfortable fused image, check calibration and tiny disparity; otherwise skip SBS.
- Check pause on display disconnect/background, time cap/rest, back/escape. No camera or USB permissions should appear.
- Do not use scores or subjective improvement to infer a change in refraction. Persistent or worsening vision symptoms need clinical evaluation.

## Research context

- Kawamori & Imura, Interaction 2025 (2025-02-23), abstract: https://www.interaction-ipsj.org/proceedings/2025/data/bib/3B-50.html
- Imura lab project: https://imura-lab.org/research/visiontraining/
- Kwansei Gakuin University, product-development agreement with MyDearest (2026-12-01): https://www.kwansei.ac.jp/news/07093.html
- XREAL One Series SBS guide (not a guarantee of Aura support): https://tutorials.xreal.com/docs/glasses/one-series/osd/3d-mode/
- Accommodative spasm systematic review: https://pubmed.ncbi.nlm.nih.gov/36384286/

The original small uncontrolled research sample and fixed-focus VR limitations do not establish adult pseudomyopia treatment efficacy. This implementation does not reproduce its clinical protocol or proprietary game. Virtual depth changes perceived perspective/vergence, not optical accommodation.
