# Real-device acceptance matrix (0.5 alpha)
Record phone/Puck Android build, APK SHA, transport, redacted status and outcome. Never record pairing code/password, Bluetooth MAC or personal traffic. Use wireless ADB only if already configured, no USB required for operation.

| ID | Test | PASS criterion | Initial state |
|---|---|---|---|
| A01 | Phone group + cellular | private DIRECT SSID shown, relay listening, normal hotspot off | NOT_RUN |
| A02 | Bonded RFCOMM pairing | selected PUCK receives correct profile; nonselected bond rejected | NOT_RUN |
| A03 | Wi-Fi specifier | exact private SSID selected and SOCKS probe succeeds | NOT_RUN |
| A04 | Manual Wi-Fi fallback | manually joined exact SSID, authenticated probe succeeds | NOT_RUN |
| A05 | VPN consent | Android establishes VPN, app HTTP succeeds | NOT_RUN |
| A06 | DNS + HTTPS | several hostnames and HTTPS pages load | NOT_RUN |
| A07 | Non-browser app | actual app data loads; phone cellular and PUCK public egress match | NOT_RUN |
| A08 | UDP/QUIC | test UDP echo/DNS and QUIC-capable app independently, verify UDP counter | NOT_RUN |
| A09 | IPv6 | IPv6 reachable when phone supports it; otherwise no unintended bypass | NOT_RUN |
| A10 | 30 min screen off | successful transfer periodically with wake lock off and on; record battery drop and thermal state | NOT_RUN |
| A11 | Cellular interruption | relay shuts down; recovers on validated cellular, same pair, no alternate uplink | NOT_RUN |
| A12 | Wi-Fi interruption | client waits/reconnects; new sessions succeed, record time; OS consent may recur | NOT_RUN |
| A13 | Stop/revoke/reset | VPN removed, relay closed, no further relay traffic, old pairing rejected after reset | NOT_RUN |
| A14 | Bluetooth PAN | actual Bluetooth-transport network detected and bound HTTPS 204 succeeds | NOT_RUN |
| A15 | Throughput/latency | 3 x 60-second TCP/UDP throughput tests, p50/p95 RTT separately; compare native hotspot and screen-off | NOT_RUN |
| A16 | Battery | same 30-minute workload at same brightness/radio settings, record battery level and temperature vs hotspot | NOT_RUN |

For A15/A16 do not report theoretical speeds as measured values. Record packet loss, stalls, reconnect time and p95 latency. Distinguish transport link, TCP CONNECT probe, Android VPN establishment, DNS, non-browser TCP and UDP successes. If no physical devices are available report NOT_RUN, never substitute CI results.

## Performance-first decision gates (provisional, not measured)

Compare 0.2, 0.3 auto-band and 0.3 prefer-5GHz, against ordinary Android hotspot as a reference only if permitted and PAN if available. Same phone/Puck, location, carrier, signal, workloads, app/codec, brightness, thermal starting range; randomize order. Record actual group MHz and screen-off behavior. At least three repeats per variant.

- Idle 30 min: battery %/mAh if exposed, CPU time/wakeups, transmitted bytes, wake-lock state; 0.3 must generate zero scheduled external health connections. Compare with 0.2.
- Active 30 min: fixed-rate 1080p streaming or controlled equivalent; record stalls, frame drops, p50/p95 end-to-end RTT, loss, throughput, energy and temperature. Keep wake lock off initially.
- 3 x 60 s downstream and upstream tests: use the same authorized Internet test endpoint; report medians and p95 latency under load. Aim for at least 80% of hotspot throughput and <= 10 ms additional median RTT in controlled same-location comparison, as provisional goals rather than promises.
- Recovery: five cellular and five Wi-Fi interruption cycles, measure time until a fresh HTTPS request succeeds, note any permission prompts. No unintended uplink fallback. If wake-lock-off fails screen-off, retest with the bounded opt-in lock rather than enabling it by default.
- Release decision: do not trade stability or idle energy for an unmeasured speed improvement. No production release until A01–A16 hardware results and benchmark evidence are attached.

## 0.4 UX regression gates

- U01: clean install role selector; phone and PUCK render only role-specific primary actions; role persists after relaunch and is changeable only when stopped.
- U02: update from 0.3; phone rotates legacy PB1 profile; PUCK asks for one new Bluetooth pairing. New PB2 Wi-Fi password is 10 digits, VPN secret stays 48 hex.
- U03: bonded Bluetooth transfer proceeds directly to guided Wi-Fi setup; no typed Wi-Fi password when system saved-network action is accepted.
- U04: test save success, already saved, denied, unsupported OEM action, and ordinary Wi-Fi selection. User can select saved SSID without typing password, or use the displayed digits when necessary.
- U05: existing exact saved Wi-Fi joined -> VPN prompt only after match. Different network / redacted SSID -> no credentials sent. Test Android 10 legacy Wi-Fi IP identity fallback and Android 12+ callback identity.
- U06: cancel, back, screen rotation, location denial and VPN consent denial leave understandable UI; no automatic repeated consent dialogs. Test foreground return from Settings and service reconnect.
- U07: previous specifier failure -> saved Wi-Fi path instead of immediate service termination. Test OEM rejection of no-internet Wi-Fi explicitly. All UX hardware results NOT_RUN until actual PUCK validation.

## 0.5 startup and pairing regression gates
- H01: Wi-Fi disabled, no SIM/data, group BUSY/unsupported, missing group callback, group with no owner IP, occupied relay port; show exact failing stage and do not remain indefinitely preparing.
- H02: verify configured group auto/2.4GHz retry, no removal of unrelated group; group IP and relay only on the intended local interface.
- H03: OS cellular validation missing: bounded HTTPS 204 fallback uses cellular Network only, stops probes once ready; reject captive portal or failed TLS.
- B01: phone server actually ready before PUCK connects, five bounded secure retries, error includes failed phase; reject wrong bonded peer.
- B02: reverse secure pairing (PUCK listener, phone client); test cancel, timeout and no insecure fallback.
- UI01: phone and PUCK role cards, static illustrations, phase progress, pairing messages, hidden unused credential cards. Check actual PUCK viewport and focus navigation.