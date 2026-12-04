# PUCK Wireless Bridge — 0.2 alpha

Standalone phone/Puck app (one APK, two roles). Separate from Eye Tools direct-Aura work. Android 10+; no USB tether, root, cloud server or ordinary Internet-sharing hotspot. The phone runs a temporary WPA2 Wi-Fi Direct group and a cellular-bound authenticated SOCKS5 relay. The PUCK joins as a Wi-Fi client; an Android VpnService routes IPv4/IPv6 through a pinned native HEV tunnel. The phone may expose a local Wi-Fi AP-like P2P group, but does not enable system tethering.

**Hardware acceptance remains NOT TESTED.** A successful APK build or SOCKS TCP probe does not prove VPN/UDP/XREAL firmware compatibility.

## First setup

1. Install the same CI debug APK on phone and PUCK. On phone, enable mobile data and Wi-Fi, then Start phone bridge. Grant Android permissions. Phone creates a persistent, randomly generated private pairing profile. Stop conflicting Wi-Fi Direct sessions first.
2. Option A (recommended if supported): bond both devices in Android Bluetooth settings. On phone tap Offer pairing and select the bonded PUCK; on PUCK tap Receive pairing and select the bonded phone within 60 seconds. The secure RFCOMM channel transfers the full profile only to the selected bonded peer. Do not use untrusted paired devices. The activity must remain open.
3. Option B: manually transfer the displayed private PB1 pairing code into PUCK. Do not post it in logs, screenshots, chat or public issues. The clipboard action is optional.
4. On PUCK tap Connect VPN and approve Android's VPN and Wi-Fi connection prompts. Wi-Fi NetworkSpecifier automatically requests the exact saved SSID and passphrase; Android may require approval again. If the firmware refuses this API, use the phone-displayed SSID/password in PUCK Settings (accept no-Internet warning), select manually joined Wi-Fi, then Connect. Manual mode requires Android to expose the exact SSID to the app, including location permission and enabled location where required. If the group IPv4 changes, transfer a fresh profile.
5. Verify actual traffic: browser HTTPS, DNS, non-browser apps, UDP/QUIC, streaming. The status probe performs authenticated SOCKS CONNECT to 1.1.1.1:443; it is not a test of end-to-end VPN data. TX/RX counters are native tunnel counters. Do not treat them as proof of a specific app working.
6. Later sessions: start phone bridge again; use saved profile on PUCK and Connect. Host reuses the encrypted profile and retries group creation/cellular recovery without user intervention while service runs. Client retries the known Wi-Fi after loss, preserving VPN while reconnecting. User approval can recur; process death, force-stop and reboot require explicit restart. No guarantee of recovery if OEM kills service, changes group IP, or revokes permission.

## Bluetooth fallback

Stop bridge and VPN first. Use phone's **system Bluetooth tethering** and PUCK's paired-device Internet access if exposed by their firmware. The app opens settings, detects a Bluetooth-transport Network and sends a bounded HTTPS 204 probe via that Network. It cannot silently toggle Bluetooth tethering, install PAN drivers, or force OEM PAN client support. RFCOMM profile transfer is distinct from PAN; it is not an RFCOMM internet tunnel.

## Screen-off and performance

Foreground services and optional phone CPU wake lock (up to 30 min per active relay; default off) support screen-off testing. Lock expires without renewal while the same relay is active; no permanent wake lock or battery-optimization exemption. 64 simultaneous authenticated control connections; TCP no-delay/keepalive, 256 KiB requested UDP receive buffers, 1400-byte VPN MTU, bounded native sessions. Host shows forwarded bytes and sampled kbit/s; client reports SOCKS TCP connection time, not gaming RTT. Real performance/battery gain not measured.

## Security / limitations

Pairing is stored locally using Android Keystore AES-GCM, no backup. Reset phone pairing while stopped to rotate credentials and re-pair client. The phone listener binds only to the group IPv4 and refuses non-public destinations. All outbound relay traffic uses a validated cellular Network. RFCOMM uses the secure bonded socket APIs. SOCKS5 itself is not independently encrypted beyond WPA2/application TLS; never use this relay on public/shared networks. Native config stays in process memory, and VPN uses a dedicated process so process-wide network binding cannot affect the phone host. The app excludes itself from its VPN to avoid recursion. It does not implement a system-wide kill switch: Android may resume normal routing when VPN is stopped/revoked, and excluded apps/system traffic may bypass the VPN. No auto-start on boot. Some firmware may not mark the local-only Wi-Fi as Internet-capable or support Android VPN at all. IPv6 is routed but real IPv6 connectivity, UDP and QUIC still need validation.

## Build

CI builds from the immutable HEV commit `0a05221275a51a884d93328c55fc2fbc9e9b6974` (SocksTun 8.0's engine) with pinned NDK 29.0.14206865, recursive pinned submodules, and a small JNI blocking adapter. Upstream and dependency license files are packaged in APK assets. The wrapper avoids the upstream async stop's unbounded wait if init fails; Android terminates only the dedicated VPN process on stop. For local build run `bash native/build.sh` before `gradle :app:testDebugUnitTest :app:assembleDebug` (Linux environment, SDK 35 + NDK). If integrated VPN fails, [upstream SocksTun 8.0](https://github.com/heiher/sockstun/releases/tag/8.0) remains a separate diagnostic client; use Global, IPv4, UDP over UDP, DNS 1.1.1.1, remote DNS off, host and credentials displayed by phone.
