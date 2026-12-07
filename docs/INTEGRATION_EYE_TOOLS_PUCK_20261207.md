# Eye Tools / Puck Wireless Bridge cross-app compatibility review

## Frozen input
Main 777ffdd252a0d65b34508c0fb4e72be8cd1edb2f. Eye PR #9 cf7015b81b9f25b71b193c98f7316609dd658726 (CI 47750471620 PASS; 792 tests, 789 passed, 3 skipped). Bridge PR #8 8cdebbc99113dc43f3199e1ee8098db03b9a8453 (CI 47299169562 / 47299169674 PASS). Full-tree comparison: 67 Eye changed paths, 28 Bridge additions, zero overlap. Two-parent merge cb0ed57c922fcc282cb4c05e224fb317bd2915b0, all 490 blob entries checked against parent trees. Independent integration/eye-tools-puck-compat branch; neither original PR nor main modified. No Shubi, ADB, camera work, or device changes.

## Source review
| Boundary | Result |
|---|---|
| Identity and UI | Separate application IDs io.github.xrealeyetools and io.github.superl3.puckbridge, separate launcher activities, Bridge also Leanback. Eye minSdk34, Bridge minSdk29, both target35. No shared UID, no cross-app API or credentials, no implicit launch/start. |
| Privileges | Eye owns USB/accessibility/overlay/Shizuku. Bridge host non-exported; VPN system BIND_VPN_SERVICE permission and dedicated :vpn process; status broadcast signature permission and package-scoped. No shared privilege or provider collision. |
| Eye direct route | AuraConnectionManager selects non-VPN USB/Ethernet, only observed 169.254.1/2.*; explicitly bound Network socket and local address; generation invalidation. The new eligibleTransport predicate extracts the existing condition without changing behavior. |
| Phone Bridge host | BridgeService selects cellular+INTERNET+NOT_VPN, uses bound DNS, TCP and UDP. Relay listens on private P2P group address. Does not start phone VPN or own Aura USB. |
| Puck VPN client | WifiIdentity requires non-VPN Wi-Fi and exact paired SSID. Dedicated process binds upstream; v4/v6 default routes, excludes only Bridge itself. Transport predicate extraction is behavior-preserving. |
| Relay private destination | Production BridgeService dialer enforces SocksRelay.publicDestination for TCP and UDP. Tests cover Aura peers 169.254.1.1/.2.1, IPv4-mapped and NAT64 forms. Never use public relay to proxy Aura local sensor/control traffic. |
| Lifecycle | Independent service/notification ownership. Bridge activity onStop cancels pairing, not active host. Eye USB leases independent. Hardware coexistence not proven. |
| VPN connected label | PuckVpnService reports connected after local relay auth and VPN establishment, before native engine traffic verified. Not proof of Internet/DNS/UDP. |
| Same-device VPN | If Eye runs on VPN-client Puck, default routes and platform VPN restrictions can block direct local sockets despite Network binding. Eye Puck direct-DeX not supported by current project scope. No global allowBypass, whole-app exclusion, private forwarding or lockdown modification. |
| Legacy One | XrealImuClient.legacySocket chooses link-local networks without the Aura transport filter after finding non-Aura USB. Preexisting ambiguity risk if other link-local networks exist. No speculative legacy change; verify One Pro + Eye while Bridge host runs. |

Keep separate apps and existing independent UI. No new cross-app status IPC, pairing secret transfer, or automatic activation. Direct Aura and Puck-connected Aura are alternative physical configurations.

## Automated gate
Both existing workflows on integration draft PR build their own APK from identical exact head. New checks parse both source manifests, verify launcher and package/authority/permission boundaries, actual APK package/SDK/signature/SHA256, and nonempty test reports. Store actual compiled manifest and cross-app-boundary.json with artifacts. Same debug signer not required; actual installed upgrade compatibility is separate. Route predicate and private destination tests exercise production functions; no runtime routing or device proof.

## Device acceptance (all NOT_RUN)
| ID | Scenario | Required outcome |
|---|---|---|
| X01 | Install both on S25 Edge | Verify each installed signer, independent launcher entries, no uninstall, no privilege crossing. |
| X02 | Eye direct only | DeX remote, NCM control and IMU. |
| X03 | Bridge phone host and Puck client | Existing PB2 pairing, actual Wi-Fi/cellular relay, VPN consent, real DNS/HTTPS/non-browser TCP/UDP. |
| X04 | Eye direct + phone Bridge host | Operate window/overlay while Puck client transfers. No link-local relay traffic or USB route substitution. |
| X05 | Both start/stop orders | Stop either without stopping the other service; return to each launcher; reopen overlay. |
| X06 | USB detach/reconnect during host | Eye invalidates old generation/leases, Bridge remains independent, no stale restore. |
| X07 | Wi-Fi/cellular loss with Eye active | Bridge visible failure/recovery; Eye does not switch local control to Wi-Fi. |
| X08 | Puck VPN revoke/disconnect | No effect on phone Eye; verify actual routing, not a kill-switch claim. |
| X09 | Switch apps/screen off | Foreground notifications, battery/thermal, wake-lock and recovery. |
| X10 | One Pro + Eye with phone host | Verify physical IMU route, audio and legacy functionality. |
| X11 | Optional Eye on Puck (separate scope) | Report actual capability and local socket/VPN restriction; do not change bypass or permissions. |
| X12 | Unrelated Wi-Fi Direct group/VPN | No foreign group removal or automatic VPN takeover. |

Follow existing Bridge A01-A16/U/H/B/UI and Eye Phase 2 matrices. Do not substitute CI for device proof. Source separation PASS with risks noted; exact-head build gate required; hardware HOLD. Keep draft and main untouched. Revalidate if either original PR advances.
