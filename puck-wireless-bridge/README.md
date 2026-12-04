# Puck Wireless Bridge (alpha)

Separate phone-side experiment, not a change to Eye Tools' direct-Aura scope. No root, USB tethering, system mobile hotspot or cloud server. Requires mobile data and Wi-Fi Direct group-owner support on the phone, and ordinary Wi-Fi association plus VPN consent on the PUCK.

Phone creates a private DIRECT group and exposes authenticated SOCKS5 on its group IPv4 address only. TCP CONNECT and standard UDP ASSOCIATE use an explicitly requested, validated cellular Network. No default-network fallback. The PUCK uses the upstream [SocksTun 8.0 APK](https://github.com/heiher/sockstun/releases/tag/8.0) (separate project; not bundled). Global VPN mode captures ordinary app traffic, unlike a browser HTTP proxy. Neither PUCK VPN compatibility nor simultaneous cellular/P2P has been demonstrated.

## Test
1. Install the phone debug APK from CI. Turn off ordinary hotspot, enable Wi-Fi/mobile data, stop other P2P sessions. Start bridge and grant permissions.
2. On PUCK install upstream SocksTun, join the displayed DIRECT SSID as a regular Wi-Fi client, and accept the no-internet warning. Do not publish credentials or screenshots.
3. In SocksTun use the displayed address/port/user/password; Global, IPv4, UDP over UDP, DNS 1.1.1.1, remote DNS off. Disable competing VPNs. Approve Android VPN prompt.
4. Verify browser HTTPS, DNS, a non-browser app, streaming and UDP/QUIC independently. Compare phone cellular public IP to PUCK VPN public IP. Record only redacted status/counters. Test with phone screen off, stop and restart, loss of cellular, no hotspot and no cable. Verify no traffic forwards after stop.
5. If failure: distinguish P2P group creation, SSID association, cellular validation, TCP authentication, VPN establish, DNS and UDP. Do not claim success merely from relay listening. Check whether PUCK rejects unvalidated Wi-Fi or VPN consent. IPv6 is a separate test; the suggested IPv4 configuration is not proof of all-protocol coverage.

Security: fresh random credentials each start, specific interface bind, max 32 concurrent control sockets, public destination filtering, no TLS interception. SOCKS authentication and payloads are not independently encrypted beyond the Wi-Fi link and application TLS; use only a private group. No persistent credential storage by this host app. The client may retain credentials. Stop if group cleanup fails; manually disconnect the generated group. No auto-reconnect in this alpha. Bluetooth PAN is a separate fallback candidate, not implemented. Wi-Fi Direct uses a temporary AP-like group, not the Android internet-sharing hotspot.
