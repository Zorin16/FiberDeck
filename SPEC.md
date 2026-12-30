# FiberDeck — HG8245 Router App Spec

Confirmed by user 2026-12-30. Router: Huawei HG8245 (plain, no suffix, 2.4GHz only,
old-style web panel at 192.168.100.1). Login username: telecomadmin (super admin).
ISP: 7 Star Telecom (local net, possible CGNAT). Inspiration app not found; build
from this spec. User's GitHub (account Zorin16) via web/gh route — user refused
the GitHub connector in the past; do not present a connector card. Public repo,
signed Release APK, in-app OTA from GitHub Releases, code pushed live with updates.

## Design baseline (all user's apps)
- Proper Material UI 3 (Material You): dynamic color, dark/light, expressive shapes.
- Handcrafted feel, polished animation on every new feature/screen/dialog/row,
  smooth low-resource performance incl. background with internet on.
- No background polling for screens the user is not looking at; cap parallelism.
- A build passing is NOT "fixed" — only on-device testing confirms. Router cannot
  be tested from the build machine; first build is a test build in that sense.
- Never show fake values: if the firmware does not expose a counter, say so in UI
  with the reason and what would unlock it.
- Router password: entered only in app, stored encrypted on phone (Keystore),
  never in repo, chat, memory, or logs.

## Confirmed feature scope (feasibility list user approved)
### Must build (firmware-independent or standard panel features)
1. Login: auto-detect gateway IP (default 192.168.100.1, editable), username
   prefilled telecomadmin, password encrypted at rest, optional biometric app lock,
   multiple router profiles.
2. Dashboard: internet status, WAN IP/gateway/DNS, router model + firmware,
   optical Rx/Tx power with health gauge, connected device count, uptime if exposed.
3. Connected devices: name, IP, MAC, Wi-Fi/LAN, online/offline, connected duration,
   MAC vendor lookup, custom name/icon saved in app, search/sort, new-device
   notification, seen history (app-recorded), Wake-on-LAN.
4. Block/unblock device via WLAN MAC filter (device disconnects from Wi-Fi).
5. Wi-Fi control: SSID name, password, on/off, channel, guest/second SSID,
   Wi-Fi QR code sharing, nearby-network channel scan with best-channel suggestion.
6. Reboot router (confirm dialog, reconnect wait animation), change router
   login password.
7. DHCP: lease list, static IP reservation per device (fixed IP).
8. Speed test (download/upload) + ping test with graph.
9. Home-screen widget + Quick Settings tile.
10. In-app OTA updater (manual check in Settings + automatic), signed release.
11. Urdu/English UI toggle if feasible without bloating; English default.

### Build if firmware exposes it (detect at runtime, degrade honestly)
- Block internet while device stays connected (IP filter; combine with static
  DHCP reservation so the rule sticks). Show both block modes in UI.
- Per-device data usage + per-device live speed (only if per-client counters exist).
- Live total bandwidth graph (poll WAN/LAN/WLAN byte counters ~2s while visible).
- Total data usage daily/monthly history recorded by app from counter deltas.
- Parental control time schedule per device; scheduled Wi-Fi on/off.
- Port forwarding, DMZ, UPnP toggle, DDNS status; CGNAT detection warning.
- Config backup download, router logs, CPU/RAM usage.

### Explicitly out
- Per-device speed limit (QoS on HG8245 is Ethernet-port rate limit only; try
  only if firmware QoS classification with rate limiting is found).
- Remote control from outside home / mobile data (no cloud; do not expose panel).
- Browsing history per device (router does not provide it).
- Editing ISP PPPoE/VLAN settings (view only), firmware upgrade from app.
- 5GHz (hardware is 2.4GHz only).

## Technical approach
- Kotlin + Jetpack Compose, Material3. Package: app.fiberdeck (matches
  app.tapedeck pattern). minSdk 26, target/compile 35 (match TapeDeck).
- No official router API: replicate the panel's own form submissions over HTTP
  to the gateway. Login flow on HG-series: token from /asp/GetRandCount.asp,
  POST /login.cgi with base64(password) and x.X_HW_Token; token may be bound
  to the TCP connection — keep one connection/session, handle the 5-strikes
  login lockout (never retry-loop wrong passwords).
- Parse panel pages (ASP/JS arrays) defensively: firmware variants differ
  (red top-menu vs blue side-menu). Feature-detect pages; missing page =
  feature shown as unavailable with reason, never a crash.
- Local toolchain: source ~/workspace/toolchain/env.sh (JDK21 + Android SDK +
  Gradle). Builds also via GitHub Actions like TapeDeck/MemePocket.
- Signing: one stable keystore from the start, passwords only in Actions
  secrets, keystore backed up outside repo at ~/workspace/fiberdeck-signing/.
  Reuse TapeDeck workflow/updater pattern, adapted names/versions.
- Release asset name: FiberDeck-v<version>.apk, tag v<version>.

## Batches
1. Protocol research (old HG8245 panel endpoints) + project scaffold + router
   client (login/session) + login screen + dashboard + devices list. Local
   compile green (assembleRelease unsigned or debug + release lint).
2. Device control: MAC block/unblock, IP-filter internet block, custom
   name/icon, vendor, history, new-device notification, Wake-on-LAN, fixed IP.
3. Wi-Fi control + guest SSID + QR + channel scan; reboot; login password;
   parental/schedule if exposed.
4. Live bandwidth + data usage (total/per-device as counters allow), speed
   test, ping; widget + QS tile; biometric lock; settings + OTA updater.
5. Icon/logo, README, GitHub repo create + push, Actions signed release v1.0.0,
   verify release + asset live, deliver APK attachment + on-device test list.
