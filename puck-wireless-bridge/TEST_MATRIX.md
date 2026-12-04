# Real-device acceptance matrix (0.2 alpha)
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
