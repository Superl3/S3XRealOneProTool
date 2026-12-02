# Aura + Galaxy S25 Edge 직결 사용성 검토 — 2026-12-02

## 범위와 판단 기준

대상은 **Galaxy S25 Edge(SM-S937N)와 XREAL Aura(USB 3318:043A)의 USB-C 직결**이다. 기존 Samsung DeX 앱과 창, 안경의 기존 3DoF 사용 흐름을 유지한다. 이번 작업은 앱의 연결 안내, 입력, 창 조작, 화면 조정 시험, 카메라 실패 처리에서 확인한 문제를 고친다. 별도 XR 장면이나 가상 화면, 휴대폰 미러링, Compute Puck을 전제로 하지 않는다. 물리 렌즈 차광과 소프트웨어 오버레이는 독립적으로 유지한다.

검토 시작점은 `experiment/dex-fov-zones`의 `eab0de9a9d86f8d36854b853c354d71887908f6e`이다. 아래의 **코드 변경**, **자동 검증**, **실기기 결과**는 서로 다른 증거다. 코드에서 실패 경로를 막았다는 사실만으로 실제 안경에서 보이는 화면이나 Samsung의 창 동작까지 확인했다고 판단하지 않는다.

## 확인한 문제와 적용 내용

| 영역 | 확인한 문제 | 적용한 변경 | 주요 코드 |
| --- | --- | --- | --- |
| 연결 안내 | 카메라 연결·권한·오류가 앱 전체의 준비 상태처럼 보였고, DeX 리모컨을 바로 여는 경로가 부족했다. 외부 화면이 사라지면 내부 화면도 선택 후보가 될 수 있었다. | 첫 화면에 **DeX 리모컨** 카드와 **창 배치 · DPI / 해상도** 진입점을 추가했다. 접근성·폰 오버레이·Shizuku 상태를 카메라와 구분한다. 카메라 오류 상세를 화면 복귀 후에도 보존한다. display 0, 내부 화면, 잘못된 ID는 리모컨 대상으로 선택하지 않는다. | [MainActivity][main], [화면 선택][selector] |
| 입력과 세션 | 대기 중인 명령이나 이전 커서 조회 결과가 새 작업에 영향을 줄 수 있었다. 외부 display ID가 바로 교체되거나 드래그 중 화면이 사라질 때 이전 입력 상태가 남을 수 있었다. | 창 명령을 실제 전송하기 직전에 작업·연결 유효성을 다시 확인한다. 오래된 커서 결과가 새 작업의 대기 상태를 지우지 못하게 한다. 마우스 열기·닫기를 해당 셸 연결에 묶고, Back/Home 대기는 **2초**가 지나면 버린다. 권한 대기 시간 초과 시에도 키를 버린다. 드래그는 시작한 화면과 자체 좌표로 종료하며, 거부된 입력은 즉시 해제한다. | [리모컨 제어][remote], [셸 연결][shell], [명령 사전 확인][preflight], [제스처 주입][gesture] |
| 폰 UI | 스크롤 설정 화면의 잘못된 `LayoutParams` 참조가 컴파일을 막았다. 짧은 화면에서 설정이 터치패드를 밀어낼 수 있었고, 설명 일부가 예전 버튼 동작을 가리켰다. DPI 시험의 유지·원복 버튼도 긴 화면 아래에 있었다. | 컴파일 오류를 수정했다. 세로·가로의 가용 높이에 맞춰 설정 영역을 제한하고 스크롤을 제공한다. 설정 행은 48dp 조작 높이를 유지한다. 3버튼 안내, 길게 누름 준비 시 진동, 접근성 클릭 동작을 정리했다. FOV 화면에는 DPI 항목으로 이동하는 버튼, 입력값 검증, 회전 시 편집 상태 보존, 고정된 시험 조작 영역을 추가했다. | [폰 리모컨][panel], [배치 계산][panel-layout], [FOV 설정][settings] |
| 화면 조정 시험 | UI 처리 지연으로 15초가 지난 뒤의 ‘유지’가 받아들여질 여지가 있었다. 셸 명령이 시간 초과된 뒤에도 실제 대기가 끝나지 않았다면 다음 시험과 겹칠 수 있었다. 픽셀 크기가 같은 DPI 변경은 이전 창 좌표·캡션 측정을 남길 수 있었다. | 단조 시계 기준의 실제 마감 시간과 남은 초를 사용한다. 만료된 ‘유지’는 받아들이지 않는다. 시간 초과 명령이 실제로 끝날 때까지 새 시험을 막고 복구 안내를 보관한다. 결과가 불확실하면 상태 조회·복구를 먼저 요구한다. DPI·작업 영역 변경 시 이전 배치/최대화 복원 정보와 측정을 무효화한다. | [시험 상태기계][trial], [화면 조정][tuner], [리모컨 제어][remote] |
| 제목 표시줄 | 캡션 조회 시간 초과나 설정 갱신이 완료되지 않은 조회를 놓아주면, 같은 셸 뒤에 `dumpsys`가 계속 쌓일 수 있었다. | 같은 셸 연결에서는 이전 캡션 조회가 완료되기 전 새 조회를 넣지 않는다. 만료된 결과는 그리지 않는다. 창 조작·연결 변경·불명확한 근거에서는 마스크를 지운다. 기존의 측정 기반 겹침, 선택적 화면 밖 캡션 이동, 노출 부분만 가리는 정책은 유지한다. | [캡션 제어][caption], [조회 소유권][caption-lease] |
| 카메라 | Aura에 UVC 인터페이스가 없어도 먼저 추적기·버퍼를 준비했다. 오류 안내가 Puck 사용을 권했고, 디버그 경로는 Aura 검사 없이 과거 One Pro USB 명령을 실행할 수 있었다. 실패 뒤에도 정상 캡처 알림이 남았다. | 현재 USB 설명자에서 카메라 인터페이스를 먼저 확인한다. 없으면 초기화를 멈추고 직접 연결의 한계를 표시한다. 불가능한 녹화 대기를 취소한다. 과거 USB 카메라 구성 명령은 검증된 Gina `3318:0436`에만 허용한다. 오류 알림에는 앱 열기와 **카메라 캡처 중지**를 제공한다. | [캡처 서비스][capture], [카메라 연결][glasses], [모델 정책][camera-policy] |
| 전력과 복구 | 캡처 서비스가 살아 있다는 이유로 분리·재시도 대기·카메라 불가 상태에서도 캡처용 CPU wake lock이 남을 수 있었다. | wake lock을 실제 파이프라인 시작/정지에 맞춘다. Aura 카메라 인터페이스가 없는 경우에는 추적기·IMU·버퍼와 캡처 wake lock을 시작하지 않는다. DeX 전용 사용을 위해 카메라 캡처를 켤 필요가 없다. | [캡처 서비스][capture] |

## 실제 사용 흐름

1. **직결 후 Samsung DeX를 켜고 Eye Tools의 ‘DeX 리모컨’ 카드를 확인한다.** 카메라 캡처를 시작할 필요는 없다. 카드가 표시하는 접근성 또는 ‘다른 앱 위에 표시’ 항목을 완료한 뒤 **리모컨 열기**를 누른다. 창 배치와 DPI/해상도 조정에는 Shizuku 연결과 권한이 필요하다.
2. **기본 조작은 옆의 세 버튼을 사용한다.** 아래 표의 길게 누르기 동작은 누름이 준비된 뒤 손을 뗄 때 실행된다. 움직임·추가 손가락·취소는 길게 누르기 실행을 취소한다. 별도의 창 닫기 버튼은 탭만으로 앱을 닫지 않는다.
3. **창 배치는 첫 화면의 ‘창 배치 · DPI / 해상도’ 또는 리모컨의 `⋯ → ⚙ → FOV 설정`에서 연다.** 중앙 비움 크기와 창 수 미리보기를 확인하고 적용한다. 미리보기의 추정값과 실제 창 수·최소 크기 검사는 다르다. 현재 연결의 원래 창 위치가 보존된 경우에만 창 위치 복원이 가능하다.
4. **DPI/해상도는 먼저 현재 상태를 조회하고 한 항목씩 시험한다.** 적용값을 읽어 확인한 뒤 15초 동안 유지 여부를 선택한다. 유지·원복 버튼은 화면 아래 고정 영역에 나타난다. 확인하지 않으면 같은 대상과 권한을 확인하여 이전 값을 복원한다. ‘유지’ 후에도 같은 연결의 최근 시험은 원복할 수 있다.
5. **캡션 관련 옵션은 각각 확인한다.** 하단 창 겹침, 최상단 캡션을 화면 밖으로 보내기, 검정 마스크는 서로 다른 동작이다. 화면 밖 이동과 마스크는 기본값이 꺼짐이다. 검정 마스크는 창의 콘텐츠 면적을 늘리지 않으며 원래 제목 표시줄의 입력도 제거하지 않는다.
6. **카메라 오류가 나면 DeX 상태와 구분해서 읽는다.** ‘카메라 인터페이스가 없음’은 현재 직결 USB에서 캡처 경로를 제공하지 않는다는 뜻이다. 같은 연결을 반복 초기화하는 것으로 성공을 표시하지 않는다. 필요하면 알림에서 카메라 캡처만 중지하고 리모컨을 계속 사용한다.

| 버튼 | 짧게 누르기 | 길게 누른 뒤 놓기 |
| --- | --- | --- |
| 공중 마우스 | 공중 마우스 켜기/끄기 | 커서 중앙으로 |
| 뒤로 | 뒤로 | 홈 |
| 창 크기 | 해당 창 최대화/이전 크기 | 저장한 FOV 배치 다시 적용 |
| 설정 안의 창 닫기 | 길게 누르기 안내 | 확인된 대상 창 닫기 |

## 증거와 검증 상태

### 이전 기기 관측값

[이전 DeX 화면 조정 문서](DEX_DISPLAY_TUNING_AND_CAPTIONS.md)에 기록된 값은 물리 모드 **1920×1080, 60/90/120Hz**, 작업 영역 **1920×1024**, density **240**, 최소 작업 높이 **456px**, 캡션 **60px**이다. 이번 수정본을 설치해서 다시 잰 값이 아니다. 이 값과 다른 화면/DPI에서는 다시 측정해야 한다.

**1920×1200 프리셋은 논리 해상도 override 시험**이다. `wm`의 기본값·override, Android의 현재 물리 출력 모드·지원 모드, 눈으로 보이는 패널 결과를 따로 확인한다. 이 프리셋이 Aura의 1200p 물리 모드를 추가하거나 펌웨어 기능을 여는 것은 아니다.

### 이번 자동 검증

| 항목 | 최종 결과 |
| --- | --- |
| 검증 대상과 커밋 식별 | 이 문서에 포함된 수정본. CI는 PR head를 직접 체크아웃하며 APK와 함께 `ci-evidence/commit.txt`에 정확한 SHA를 저장한다. |
| 전체 `testDebugUnitTest` 로컬 결과 | **성공** — 97개 보고서, 총 704개 중 701개 통과, 3개 조건부 생략, 실패 0, 오류 0. JDK 17 / Android SDK 35에서 실행했다. |
| `assembleDebug` 로컬 결과 | **성공** — `app-debug.apk`, 40,696,053 bytes. 아래 SHA-256은 로컬 빌드의 식별값이다. CI APK의 식별값은 해당 산출물의 `ci-evidence/sha256.txt`를 사용한다. |
| GitHub Actions 검증 기록 | [PR #5의 Checks](https://github.com/Superl3/S3XRealOneProTool/pull/5/checks)와 PR 본문에 최종 head의 실행 URL·결과를 기록한다. 성공한 실행은 APK, SHA, `tests.json`, 체크섬을 같은 산출물에 포함한다. |
| 이번 수정본의 실제 Aura/S25 Edge 확인 | **미실시 — 아래 항목을 기기에서 확인해야 함** |

로컬 APK SHA-256: `fa0feb56422622fecec02310754b794a3603e1e1fea66a228baca76aebf8f670`.

생략된 3개는 기존의 선택적 실제 카메라 프레임 재생 및 HEVC/MJPEG 녹화 입력 테스트다. `EYE_FRAMES_DIR` 또는 `EYE_E2E_DIR`의 입력 자료가 제공되지 않아 생략되었으며, 통과로 계산하지 않았다. 이번에 추가한 회귀 테스트는 모두 실행되었다.

추가 자동 검증은 이전에 잘못된 화면을 선택하던 경우, 검증되지 않은 USB 모델에 대한 레거시 명령 차단, 입력의 취소/길게 누름, 화면 조정 만료·복원·늦은 응답, 캡션 조회 중복 방지 등을 대상으로 한다. 자동 테스트 통과가 실제 안경에서의 캡션 가림, 글자 가독성, 발열 또는 소비전력을 입증하지는 않는다.

## 집중 실기기 확인

최종 APK와 커밋을 확인하고, 실패하면 동작 순서·현재 display ID·화면/DPI·관련 로그를 함께 기록한다. 관측이 끝난 항목만 완료 처리한다.

| 시나리오 | 동작 | 확인할 결과 |
| --- | --- | --- |
| 드래그 중 분리 | 시스템 커서와 오버레이 커서 각각에서 드래그 중 USB를 분리하고 다시 연결한다. | 새 연결에 누름 상태가 이어지지 않고 다음 탭·드래그가 정상이다. 사라진 화면으로 늦은 동작이 반복되지 않는다. |
| 외부 display ID 바로 교체 | 외부 화면이 null을 거치지 않고 다른 ID로 바뀌는 경우를 재현한다. | 이전 마우스·셸·대기 키가 새 화면에 적용되지 않는다. 내부 폰 화면으로 입력 대상이 넘어가지 않는다. |
| 픽셀 크기는 같은 DPI 변경 | 창 배치 후 해상도는 유지한 채 DPI만 시험한다. | 이전 캡션·최소 크기·창 복원 정보가 무효화되고 현재 상태로 다시 배치하도록 안내한다. 오래된 좌표가 복원되지 않는다. |
| 만료된 유지·지연된 셸 | 15초 만료 뒤 ‘유지’를 누르거나 UI 복귀를 늦춘다. 셸 응답 지연도 확인한다. | 시간이 지난 유지는 받아들이지 않고, 같은 대상이 확인될 때 원복한다. 끝나지 않은 명령 위에 새 시험을 겹치지 않는다. 늦은 Back/Home이 다른 앱을 조작하지 않는다. |
| 카메라 인터페이스 없음 | UVC가 없는 현재 Aura 연결에서 카메라 캡처를 요청한다. | 이유가 즉시 표시되고 앱 복귀 후에도 남는다. 캡처 초기화·녹화 대기가 멈추며, 캡처 wake lock이 잡히지 않는다. 카메라 캡처를 중지해도 DeX 리모컨은 사용 가능하다. |
| 알림창·키보드 | 리모컨 위에서 알림창을 내리고 입력기를 연다. 창 닫기를 길게 누르다가 스크롤·추가 손가락으로 취소한다. | 가려진 폰 컨트롤이 실행되지 않고 취소가 닫기로 변하지 않는다. 키보드 표시 설정은 연결 종료 시 이전 상태로 돌아간다. |
| 세로·가로와 하단 조작 | 설정을 펼친 채 폰을 돌리고, 숫자를 편집한 뒤 화면 조정 시험을 시작한다. | 터치패드와 세 버튼이 남고 설정 끝까지 스크롤할 수 있다. 미저장 편집값이 유지된다. 카운트다운·유지·원복 버튼이 시스템 바와 키보드 위에서 접근 가능하다. |
| 캡션과 실제 창 결과 | 겹침·상단 화면 밖 이동·80%/검정 마스크를 각각 시험하고 창을 이동·겹침·분리한다. | 요청한 창 좌표와 읽어온 좌표를 비교한다. 앱 내용·독·시스템 창을 잘못 가리지 않는지 눈으로 확인한다. 마스크가 늦거나 틀리면 옵션을 끈다. |

## 복구의 경계

화면 시험 전 이전 override와 복구 안내를 저장한다. 그러나 프로세스 종료, 케이블 분리, Shizuku 권한 소실 뒤에는 자동 원복을 보장할 수 없다. 저장된 안내의 대상 ID를 **현재 Aura 화면 ID**와 대조해야 하며 폰 화면 ID 0에 적용하면 안 된다. 다른 설정이 끼어들었거나 결과가 불명확하면 추측해서 덮어쓰지 않는다. DPI/작업 영역 변경으로 무효화된 예전 창 배치는 자동 재실행하지 않는다.

드래그 종료의 1초 보호 처리는 사라진 화면의 콜백이 오지 않을 때 앱 내부 상태가 영구히 남지 않게 하는 장치다. 실제 터치 해제 여부는 기기 확인 대상이다. 캡션 마스크 역시 좌표와 창 계층을 활용하는 선택적 오버레이이므로, 광학적 가림이나 완전한 입력 동기화를 보장하지 않는다. 직결 RGB 카메라의 실제 프레임과 새로운 물리 출력 모드는 이번 사용성 수정으로 확보했다고 주장하지 않는다.

[main]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/MainActivity.kt
[selector]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/overlay/DexDisplaySelector.kt
[remote]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/RemoteDexController.kt
[shell]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/RemoteShellBridge.kt
[preflight]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/CommandPreflight.kt
[gesture]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/input/GestureInjector.kt
[panel]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/RemoteControllerOverlay.kt
[panel-layout]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/RemotePanelLayout.kt
[settings]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/FovZoneSettingsActivity.kt
[trial]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/DexDisplayTrial.kt
[tuner]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/DexDisplayTuner.kt
[caption]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/CaptionMaskController.kt
[caption-lease]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/remote/CaptionQueryLease.kt
[capture]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/service/EyeCaptureService.kt
[glasses]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/capture/GlassesConnection.kt
[camera-policy]: ../xreal-hand-mouse/app/src/main/kotlin/com/raphael/handmouse/capture/AuraCameraPolicy.kt
