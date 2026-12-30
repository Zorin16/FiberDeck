# FiberDeck — HG8245 Panel Protocol Notes

How FiberDeck talks to the router, what is verified, and what is still a
guess. Confidence: **HIGH** = multiple independent public sources agree;
**MEDIUM** = one credible source; **LOW** = inferred / screenshot-only /
unverified for the plain old red-top-menu HG8245.

**Scope warning:** almost no public source documents the *plain* HG8245 at
protocol level. Most exact paths/constructors come from HG8245H, HG8145V5,
EG8145V5, HS8145C5, EG8041V5 or HG8245X6 firmware. They are strong
candidates, but every path and field order needs on-device capture against
the user's unit before being treated as confirmed for that firmware.
FiberDeck therefore feature-detects every page at runtime and degrades to
an honest "unavailable / could not read" state instead of crashing or
inventing values.

## 1. Login

v2.1.0 audit: login/cookie code byte-identical to v1.4.0
(LoginScheme zero diff). One admin session at a time — a browser
panel session can block the app; exactly one credential attempt
per Connect, no silent retry.



### Token + login sequence — HIGH (general scheme)

1. `POST /asp/GetRandCount.asp`, empty body → one-time token as plain text,
   prefixed with a BOM (strip leading U+FEFF / EF BB BF and whitespace).
   GET also works on some firmware (HG8245H gist); POST is what captured
   browser logins do, so FiberDeck POSTs.
2. `POST /login.cgi`, `application/x-www-form-urlencoded`, fields:
   - `UserName=<username>`
   - `PassWord=<base64(password)>` — standard base64, not hashed, on most
     firmware. Caveat (MEDIUM): some older firmware reportedly uses
     MD5/SHA256-hex instead; plain HG8245 is exactly that risk case.
     Verify on device; never retry-loop (lockout below).
   - `Language=english`
   - `x.X_HW_Token=<token>`
3. Success sets session cookie and returns a page referencing `index.asp`.

### Headers / cookies

- Session cookie is literally named `Cookie`, value like
  `sid=<hex>:Language:english:id=1` (HIGH for `sid` inside a `Cookie`
  cookie; exact suffix MEDIUM).
- Some captures send a pre-login `Cookie=body:Language:<lang>:id=-1` on the
  login POST only (MEDIUM, one capture); minimal scripts send none and
  succeed on newer firmware. **On-device evidence 2026-12-30:** the plain
  HG8245 rejected FiberDeck v1.0.0's bare token+POST flow (no login-page
  load, no pre-login cookie) with credentials that work in the browser.
  Since v1.0.1 FiberDeck replicates the browser sequence: GET the login
  page, detect the password transform/fields from its JS
  (`LoginSchemeDetector`), token POST with XHR headers, pre-login cookie
  on the login POST only, ~0.7 s pacing before submit, base64 padding
  left unescaped in the form body. Retest pending.
- `Origin`/`Referer` browser headers are not universally required (HIGH);
  FiberDeck sends them as harmless insurance for the old panel.
- Write-operation CSRF token is a *different* token (`GetRandToken.asp`,
  possibly `/html/ssmp/common/GetRandToken.asp`, MEDIUM) and/or an
  `onttoken` hidden field embedded in form pages. Needed from Batch 2.

### Token bound to TCP connection? — disputed, firmware-specific

- HG8245X6 capture: yes — token fetch and login must share one socket,
  separate connections silently rejected (MEDIUM, detailed single source).
- HG8145V5 / HG8245H scripts use separate connections successfully (HIGH
  for those firmwares).
- FiberDeck uses one persistent raw socket for the pair, satisfying both.

### Success / failure detection

Success = `Set-Cookie` containing `sid=` and/or body containing
`index.asp`; failure = login page again, no `sid` (MEDIUM-HIGH combined
heuristic). No distinct HTTP error code is documented.

### Lockout — design for the strictest

- Newer Huawei ONT docs: locked **1 minute after 3 consecutive** wrong
  logins; idle logout after **5 minutes** (HIGH for newer firmware).
- HG8245X6 TTNET2: 5 strikes, seconds-scale cooldown; login page exposes
  `errloginlockNum` / `LockLeftTime` / `LoginTimes` variables (MEDIUM).
- Plain HG8245 threshold unknown (LOW; assume 3 strikes / ~1 minute).
- App rule: **one login attempt per user action, never auto-retry
  credentials**, surface `LockLeftTime` when present.

### Session behaviour

- **Single admin session (HIGH):** logging in ends any other session of
  that account (browser panel ↔ FiberDeck kick each other). Disclosed in
  the login UI.
- Idle timeout ~5 min on newer firmware (MEDIUM); assume similar.
- Logout endpoint: **unknown** (LOW) — tools log out but no source gave
  the exact path. Do not guess; capture the panel's Logout href on device.
  FiberDeck currently just closes the socket locally.
- Expiry detection (LOW, inferred): an authenticated `.asp` request
  returns the login page (contains `login.cgi` + `UserName`/`PassWord`
  fields) instead of data → treat as expired, re-login **once**.

## 2. Status pages

### General format — HIGH

Pages embed data as JS constructor arrays, e.g.
`var UserDevinfo = new Array(new USERDevice(...),...,null);`, often with a
`function Name(field1, field2, ...)` declaration naming fields in order.
String values may contain `\xHH` hex escapes that must be decoded.
Constructor argument order "often differs slightly" between ISP firmwares
(HIGH as a risk) — parse defensively, map by position + content shape.

### Connected / user devices — best documented

- Prime with `GET /html/bbsp/common/lanuserinfo.asp` (some firmware only
  refreshes device state after this), then
  `GET|POST /html/bbsp/common/GetLanUserDevInfo.asp` (HIGH paths/format).
- `USERDevice` field order (MEDIUM-HIGH):
  `Domain, IpAddr, MacAddr, Port, IpType, DevType, DevStatus, PortType,
  Time, HostName, IPv4Enabled, IPv6Enabled, DeviceType`
  - `Port` e.g. `SSID1` (Wi-Fi) or LAN port name; `DevStatus`
    `Online`/`Offline`; `Time` = online duration (MEDIUM); `DevType`
    semantics unclear (values like DHCP/Static seen; LOW).
  - No lease-time and no byte-counter fields in this constructor.
- Lease info may come from `GetLanUserDhcpInfo` (MEDIUM it exists on
  EG8041V5; full path/fields LOW).
- Plain HG8245's Status menu (manual/screenshot) lists WAN, VoIP, WLAN,
  Eth Port, DHCP, Optical, Battery, Device Information, Remote Manage —
  possibly **no** User Device page at all (MEDIUM). If
  `GetLanUserDevInfo.asp` 404s on the user's unit, Batch 2 must fall back
  to DHCP info + WLAN associated-device lists.

### Device information

- Old plain HG8245 UI fields (MEDIUM): Product Name, Description, Mac,
  Hardware Version, Software Version, ONT Registration Status. No CPU/mem/
  SN/uptime on that screenshot (newer models add all of those).
- Exact `.asp` path unverified (LOW). Candidates FiberDeck tries:
  `/html/ssmp/deviceinfo/deviceinfo.asp`, `/html/status/deviceinfo.asp`,
  `/html/bbsp/common/deviceinfo.asp`, `/deviceinfo.asp` (one source claims
  the last exposes `var OntSN = '...'` pre-auth on newer ONTs, LOW).
  `stDeviceInfo(...)` constructor seen on EG8041V5 (MEDIUM, field order
  unknown). FiberDeck parses label/value tables + `OntSN`.

### WAN information

- Old manual UI fields (HIGH): connection status, IP acquisition mode,
  IP address, subnet mask. Gateway/DNS/VLAN/uptime/bytes not documented
  for plain HG8245 (LOW).
- Newer firmware (HIGH): names like `2_INTERNET_R_VID_200`, Connected/
  Disconnected, VLAN/Priority, public IPv4, PPPoE username.
- Exact path/constructor unverified (LOW). Candidates tried:
  `/html/bbsp/waninfo/waninfo.asp`, `/html/status/waninfo.asp`,
  `/html/bbsp/common/waninfo.asp`, `/html/bbsp/wan/waninfo.asp`.
  FiberDeck maps any `*Wan*` constructor args by content shape
  (name/status/IP shapes) and falls back to label/value tables.

### Optical information

- UI fields (HIGH): Optical Signal Sending Status, TX Optical Power
  (dBm, ref 0.5–5), RX Optical Power (dBm, ref −27 to −8), Working
  Voltage (mV, ref 3100–3500), Bias Current (mA, ref 0–90), Working
  Temperature (°C, ref −10..+85). Newer panels add OLT info.
- Exact path unverified (LOW). Candidates tried:
  `/html/ssmp/opticinfo/opticinfo.asp`, `/html/status/opticinfo.asp`,
  `/html/bbsp/common/opticinfo.asp`, `/html/ssmp/opticalinfo/opticalinfo.asp`.
  Parsed from label/value tables.

### Ethernet / DHCP / WLAN information

- Eth Port Information UI: duplex, speed, status per port (HIGH fields;
  path LOW). No byte counters mentioned in the old manual.
- DHCP Information page exists in the old menu (HIGH); fields LOW.
- WLAN Information page exists (HIGH); newer firmware shows per-SSID
  enable/channel and associated clients with RSSI/link rate
  (`stAssociatedDevice` on EG8041V5, MEDIUM). Plain HG8245: 2.4GHz,
  up to 4 SSIDs.

## 3. Traffic counters

- **Per-client/per-device byte counters do NOT exist on this firmware
  family (HIGH).** Live-tested HS8145C5 dashboard: stock ISP modems count
  exact bytes for (1) whole WAN connection, (2) each Wi-Fi SSID, (3) each
  LAN port — not per phone sharing an SSID. The `USERDevice` constructor
  corroborates (no byte fields). FiberDeck must never promise per-device
  usage; at best attribute an SSID/port total when one device uses it, or
  show an explicitly-labelled estimate. (Spec already says this.)
- **WAN counters on newer firmware (MEDIUM/HIGH):** `new WaninfoStats(...)`
  and `new stPacketInfo(...)` on `.asp` status pages; 32-bit counters wrap
  at 4 GiB — diff with wrap handling for live bandwidth. Exact page/field
  order LOW.
- **SSID / LAN-port counters (MEDIUM newer; LOW plain HG8245):** per-SSID
  and per-port bytes/packets/errors on newer units; old manual's Eth/WLAN
  pages describe only status/speed/duplex.
- SSH WAP CLI `display bbsp stats wan` gives `BytesSent`/`BytesReceived`
  on HG8245H5 (MEDIUM); plain HG8245 SSH availability unknown (LOW).
  Possible later fallback, not Batch 1.

## 4. Config pages (Batch 2/3 inputs)

Headline: public sources do not index most exact `.asp` paths for the old
red-menu HG8245, but the mechanism is shared family-wide — the panel is a
thin layer over a TR-098 tree (`InternetGatewayDevice.…`, Huawei `X_HW_`
extensions). **Strategy: discovery-driven.** After login, fetch the
menu/frame pages, extract real page URLs, then parse each page's own JS
for constructor signatures and `set.cgi?x=…` action strings instead of
hard-coding guessed paths. FiberDeck already harvests `.asp` links from
`/index.asp` and merges them into its candidate lists.

### Common write protocol — HIGH

- `POST add.cgi` / `set.cgi` / `del.cgi` relative to the page's directory,
  query `?x=<tree path>&RequestFile=<page path>`, body `x.<Field>=<value>`
  plus `x.X_HW_Token=<token>`. Add = parent collection path; edit/enable =
  instance path; delete names the instance (exact delete format LOW).
- Second object rides along as `&y=<tree path>` with `y.<Field>=…`
  (verified in save+reboot).
- Token: every form page embeds hidden `onttoken` (id `onttoken` /
  `hwonttoken`); scrape from the form page, send as `x.X_HW_Token`, fetch
  fresh per write (MEDIUM single-use-ish). `GetRandToken.asp` on newer
  firmware (MEDIUM).
- Reads: constructor rows, first arg usually the instance tree path
  (`Domain`), `\xHH`-escaped strings, arrays end with `null`. Parse
  signature + calls generically; field order varies (HIGH).
- Write response returns the RequestFile page (403 on bad token/session);
  success is not signalled — **read back to confirm** (MEDIUM).
- Config changes may need `…X_HW_DEBUG.SSP.DBSave` to survive reboot on
  some firmware (MEDIUM); panel Apply usually persists — verify.

### WLAN basic/security

- Menus (HIGH): WLAN → WLAN Basic / Advanced Configuration (red menu).
  Basic fields: Enable WLAN, per-SSID name/enable/broadcast/WMM/max
  clients, Authentication Mode, Encryption Mode, WPA PreSharedKey,
  group-key interval, Enable WPS + mode. Advanced: channel (auto/1–13),
  TX power %, mode b/g/n, width 20/40, regulatory domain.
- Tree (HIGH): `InternetGatewayDevice.LANDevice.1.WLANConfiguration.<n>`
  (n=1 SSID1 2.4GHz) fields `Enable`, `SSID`, `SSIDAdvertisementEnabled`,
  `BeaconType` (`11i`=WPA2), `WPAEncryptionModes`/`IEEE11iEncryptionModes`,
  `WPAAuthenticationMode`/`IEEE11iAuthenticationMode` (`PSKAuthentication`),
  `Channel`, `AutoChannelEnable`, `ChannelBandwidth`, `RegulatoryDomain`.
  Radio master likely `…LANDevice.1.X_HW_WlanEnable` (MEDIUM).
- Password (HIGH): `…WLANConfiguration.<n>.PreSharedKey.1.KeyPassphrase`;
  page JS objects `stPreSharedKey`/`stWEPKey`/`stWpsPin` (MEDIUM) — the
  basic page leaks keys in source, handle with care, never log.
- Write shape (MEDIUM/LOW): `set.cgi?x=…WLANConfiguration.1` +
  `x.Enable/x.SSID/x.BeaconType…`, key via `&y=…PreSharedKey.1` +
  `y.KeyPassphrase` (copy exactly what page JS sends). Page path LOW.
- Guest = enable SSID2–4 (MEDIUM); no dedicated guest feature, client
  isolation undocumented (LOW). WPS wire field LOW. Scheduled Wi-Fi
  shutdown is newer-firmware only (MEDIUM); assume absent, app-timer
  fallback.

### WLAN MAC filter (block = disconnect from Wi-Fi)

- Menu (HIGH): Security → WLAN MAC Filter Configuration. Fields: enable,
  global Blacklist/Whitelist mode, entries SSID Index + Source MAC.
  Mode switch may clear rules (MEDIUM).
- Feasibility proven by hg-router (HIGH); wire endpoint/fields LOW
  (likely `X_HW_Security…` list, `add.cgi`/`del.cgi`). Distinct from
  plain LAN MAC filtering, which blocks internet not association.

### IP filter (block internet, stay connected)

- Verified (HIGH, HG8245H gist): page `html/security/ipincoming.asp`;
  `POST html/security/set.cgi?x=InternetGatewayDevice.X_HW_Security&
  RequestFile=html/security/ipincoming.asp`, body `x.IpFilterInRight=0|1`
  + token, Referer = page. Semantics of `IpFilterInRight` (enable vs
  right/mode) MEDIUM — determine on device. Outgoing twin
  `ipoutgoing.asp`/`IpFilterOutRight` expected (LOW).
- Rule UI (HIGH newer): mode Blacklist/Whitelist/Hybrid, protocol,
  priority, direction, LAN start/end IP + port, WAN IP + port, action.
- Recipe (MEDIUM): static-reserve device IP, outgoing blacklist rule
  LAN start=end=device IP, protocol ALL. Rule-list object/field names
  LOW — harvest from page JS.

### LAN / DHCP

- Menus (HIGH): LAN → DHCP Server Configuration; LAN → DHCP Static IP
  Configuration.
- Tree (HIGH): `…LANDevice.1.LANHostConfigManagement` —
  `DHCPServerEnable`, `MinAddress`, `MaxAddress`, `DHCPLeaseTime`,
  `SubnetMask`, `DNSServers`, `IPRouters`.
- Static reservation (HIGH, verified):
  `POST /add.cgi?x=InternetGatewayDevice.LANDevice.1.
  LANHostConfigManagement.DHCPStaticAddress` body
  `x.Yiaddr=<ip>&x.Chaddr=<mac>&x.Enable=1&x.X_HW_Token=…`.
  Edit/delete on `…DHCPStaticAddress.<i>` (MEDIUM).

### Port mapping / DMZ / UPnP / DDNS

- Menu (HIGH): Forward Rules → Port Mapping Configuration;
  **telecomadmin-only** (hidden for root). Fields: enable, WAN Name,
  protocol, start/end external/source/internal ports, mapping name,
  internal host.
- Tree (HIGH generic, MEDIUM Huawei):
  `…WANDevice.1.WANConnectionDevice.<i>.WANPPPConnection.<j>.
  PortMapping.<k>` — `PortMappingEnabled`, `PortMappingProtocol`,
  `ExternalPort`, `InternalPort`, `InternalClient`,
  `PortMappingDescription`, `RemoteHost`. Range extensions + WAN-name
  mapping LOW; constructor Domains carry the truth. CGNAT (possible on
  7 Star local net) makes external forwarding moot (HIGH).
- DMZ: UI HIGH, wire LOW. UPnP (MEDIUM-HIGH):
  `set.cgi?x=InternetGatewayDevice.X_HW_MainUPnP`, `x.Enable=0|1`.
  DDNS: UI HIGH on H-class, presence/wire on plain HG8245 LOW.

### Parental control

- Likely **absent** on plain HG8245 (arrived ~V300R015); Security → URL
  Filter instead (MEDIUM). Where present: templates (name, validity,
  per-weekday allowed windows, URL blacklist/whitelist) bound to devices
  by MAC (HIGH UI); wire LOW. Fallback: app timer toggling IP/MAC filter.

### System tools

- Reboot (HIGH): `POST <dir>/set.cgi?x=InternetGatewayDevice.
  X_HW_DEBUG.SMP.DM.ResetBoard&RequestFile=<page>`, body token only.
  Save+reboot adds `x=…SSP.DBSave&y=…ResetBoard`; save-only `SSP.DBSave`.
- Factory restore: page candidates `html/management/reset.asp` etc.;
  exact `x=` object LOW. Destructive — gate hard.
- Modify login password: UI HIGH (old/new/confirm, current account),
  wire LOW; may be base64 like login (LOW guess).
- Config backup (HIGH): page `html/management/cfgfile.asp`;
  download `POST cfgfiledown.cgi?&RequestFile=html/management/cfgfile.asp`
  + token → XML (possibly encrypted); upload
  `POST cfgfileupload.cgi?RequestFile=html/management/reset.asp&
  FileType=config&RequestToken=…` multipart field `browse` + `onttoken`,
  then reboot. Admin-only (`curUserType == '0'`).
- User Log: menu HIGH, path/format LOW.
- Firewall level / DoS: newer firmware (MEDIUM), wire LOW.
- ACL precise access (HIGH, newer): `html/bbsp/portacl/newacl.asp`,
  `set.cgi?x=…X_HW_Security.AclServices.AccessControl.List.<i>` with
  `x.Priority/x.SrcPortName/x.ServicePort/x.SrcPortType/x.SrcIp/x.Mode`
  (0=Permit).

### Accounts

root: Status, WLAN basic/advanced, MAC filters, own password, reboot
(MEDIUM). telecomadmin additionally: WAN, Forward Rules, config
download/upload, firmware, ACL, most Security (HIGH/MEDIUM). FiberDeck
logs in as telecomadmin but feature-detects anyway.

## 5. Firmware-family differences

- **Old red top-menu (plain HG8245):** minimal Status menu, no Home Page
  diagram, possibly no User Device page, no CPU/mem. Manual WAN fields
  minimal.
- **Newer blue side-menu (HG8245H/H5/W5, HG8145V5, EG8145V5, HS8145C5):**
  Home Page + System Information, CPU/mem, SN, packet stats,
  `WaninfoStats`/`stPacketInfo`, documented 3-strike lockout + 5-min idle.
- Login core is shared (HIGH); token-connection binding, lockout count,
  password encoding, `.asp` paths and constructor order vary by ISP
  firmware (HIGH as a risk).

## 6. On-device capture checklist (first user test)

1. Does login succeed with base64 `PassWord` on the plain HG8245?
2. Which candidate paths return real pages (device/WAN/optical/devices)?
3. Does `GetLanUserDevInfo.asp` exist, and is the `USERDevice` order as
   documented?
4. Lockout threshold/duration; `LockLeftTime` present?
5. Logout link href; session-expiry response shape.
6. Any packet counters (`WaninfoStats`/`stPacketInfo`) anywhere?
7. Config page paths + write tokens (Batch 2/3 features).

## 7. Batch 2 implementation notes (compiled only, not device-verified)

- Write engine (`router/PanelWrite.kt` + `DeviceControlClient.kt`): form
  page fetch → scrape `onttoken`/`hwonttoken` (GetRandToken endpoints as
  fallback) → POST `add/set/del.cgi` with `x.X_HW_Token` → **read back**
  the same page. Results are typed Confirmed / SentButUnconfirmed /
  Unavailable / Failed; Confirmed requires read-back evidence. A write
  POST is never resent on a stale socket or after session expiry.
- WLAN MAC filter: fully discovery-driven (menu-link discovery incl.
  second-level menu/frame pages, page must identify as WLAN + MAC
  filter; a LAN MAC filter page is rejected with its own reason).
  Entry MAC/SSID/enable fields and add collection come from constructor
  signatures, `addParameter('x.…')` hints and `add.cgi` action strings;
  unidentifiable fields → Unavailable, no guessed write. Whitelist mode
  is never added to (would allow the device and risk kicking others);
  mode switch only when the page's own select options give the
  blacklist value. Delete uses the entry instance Domain.
- IP filter: outgoing page preferred, verified incoming page fallback;
  rule LAN-IP/protocol fields discovery-driven; static reservation
  first; enable via verified `html/security/set.cgi` +
  `x.IpFilterInRight=1` (outgoing twin `IpFilterOutRight` LOW),
  semantics still unverified and disclosed in UI/results. Unblock
  deletes the rule only, leaving the global filter and reservation.
- DHCP reservation add uses the verified `/add.cgi` endpoint exactly;
  edit/delete use the instance Domain from the reservations page.
  Validation: inside LAN subnet (mask read from DHCP page, /24 assumed
  and disclosed otherwise), not gateway/network/broadcast, conflicts
  with existing reservations reported before sending.
- Still to capture on device: real MAC/IP filter page paths, field
  names, mode/enable value mappings, delete format, IpFilterInRight
  semantics, whether writes persist across reboot without DBSave.

## 8. Batch 3 implementation notes (compiled only, not device-verified)

- Wi-Fi control (`router/WifiControl.kt` + `WifiControlClient.kt`):
  WLAN basic/advanced pages discovery-driven (menu links ranked by
  keyword, then static guesses; page must identify itself — MAC-filter
  and associated-device pages are rejected). SSID rows are
  `…WLANConfiguration.<n>` constructor rows; password rows are
  `…PreSharedKey.1.KeyPassphrase`, held in memory only, redacted from
  toString, never logged/persisted, revealed only on explicit tap.
  Writes reuse the Batch 2 engine: only changed fields, password as
  the `y=` object, field names from constructor signatures /
  `addParameter` hints / select options; unidentifiable fields →
  Unavailable, no guessed write. Read-back confirms; SSID/password/
  radio changes drop this phone off Wi-Fi, so an unreadable read-back
  is SentButUnconfirmed with rejoin guidance (read retries ×3 for
  radio retune, write never resent). Guest = SSID2; only one instance
  → honest unavailable; no documented client isolation, disclosed.
  Radio target `LANDevice.1` + page-named WlanEnable field (MEDIUM);
  radio-off warns the app cannot turn it back on over Wi-Fi.
- QR: `WIFI:T:WPA;S:…;P:…;;` with `\ ; , : "` escaping, ZXing core
  3.5.3 (cached dependency, R8-stripped), share via FileProvider PNG
  in app cache (one rolling file). Password visible only behind
  explicit reveal; dialog warns the QR contains the password.
- Channel scan is phone-side (WifiManager): API 33+
  NEARBY_WIFI_DEVICES (neverForLocation), API 29-32 fine location +
  location services, scan-throttle and cached-result age surfaced
  honestly. Congestion scoring over channels 1-13 with overlap
  spread, own SSIDs excluded, recommendation among 1/6/11 with a
  stay-if-nearly-as-clear rule; apply goes through the confirmed
  channel write path.
- Reboot: system-tools page discovery for token/RequestFile, POST
  `set.cgi?x=…X_HW_DEBUG.SMP.DM.ResetBoard` (HIGH) sent exactly once;
  fallback token from another identified form page. Then reachability
  probing (TCP + `GET /`, no login attempts) up to 3 min, one
  re-login on return, honest timeout. Never resends.
- Modify login password: form fields + plain-vs-base64 encoding
  discovered from page JS; unknown encoding → Unavailable (a guessed
  write could lock the user out). Sent change is verified by exactly
  one login with the new password; only then is the encrypted stored
  profile updated. Unverified → manual profile-update offer.
- Parental/URL-filter/scheduled-Wi-Fi: feature-detected; if present,
  templates read + enable toggle with read-back (create/edit stays in
  panel). If absent (expected), honest unavailable card plus opt-in
  app-side schedule fallback (default off): JobScheduler 15-min job
  toggling Batch 2 IP-filter blocks for selected devices in a daily
  window (overnight supported). Disclosed: phone must stay powered
  on home Wi-Fi, each change logs in (single-session kick), ~15-min
  lag. Bad/locked credentials disable it with a notification.
- Still to capture on device: real WLAN basic/advanced page paths
  and field spellings, radio object, whether SSID/password writes
  need DBSave to persist, modify-password encoding, system-tools
  page path, parental presence.

## 9. Batch 4 implementation notes (compiled only, not device-verified)

- Traffic counters (`router/TrafficCounters.kt` + `TrafficClient.kt`):
  discovery probes menu-linked status pages first (keyword match), then
  static candidates, bounded at 16 pages, sequential on the single
  session. Constructor rows are parsed by signature field names
  (BytesReceived/Sent, Rx/TxBytes, packets); known counter constructors
  without a signature fall back to TR-098 Stats order and are flagged
  `mappingAssumed` in the UI; label-table bytes are a last resort.
  Scope/id from domain (WLANConfiguration.n = SSIDn,
  LANEthernetInterfaceConfig.n = LANn, WAN name). No counters found =
  honest unavailable card listing every page checked and its outcome;
  per-device usage is never invented (attribution only as an explicitly
  labelled SSID/port total when exactly one known device uses it).
  32-bit wrap unwrapped only when plausible (previous in upper half,
  delta < 2^31); otherwise treated as reset/reboot with unknown bytes.
- Live bandwidth: ~2 s polling only while the Bandwidth segment is
  visible and app foregrounded; stops on leave/background/error.
  Polling never re-logs in after session expiry (would kick the other
  session); Resume refreshes once, then polling waits for that login.
  One opportunistic counter read after connect/refresh feeds usage
  history; full discovery at most once per session.
- Usage history (`data/UsageHistory.kt`): samples only from real
  counter deltas, coalesced per minute, capped at 4000; gaps flagged,
  resets recorded as unknown (never zero), daily 7 / monthly 6 buckets,
  clear-history in UI. Totals are a floor (only periods FiberDeck read
  counters), disclosed in UI.
- Speed test (`data/SpeedTest.kt`): Cloudflare public measurement
  endpoints (developers.cloudflare.com/network-quality docs, checked
  2026-12-30): `GET /__down?bytes=N`, `POST /__up?bytes=N`, latency via
  `__down?bytes=0`, parallel streams over t0-t3 hosts, ramp rounds that
  stop once a round takes ~2.5 s, cancel disconnects. Labelled as this
  phone's link; data-usage warning (~60-90 MB) before starting.
- Ping (`data/PingTest.kt`): `/system/bin/ping -n -i 1 -W 2` parsed
  line-by-line with sequence-gap loss samples; TCP-connect fallback
  explicitly labelled when no usable ping binary. Host validated.
- Settings: theme system/light/dark (dynamic color kept), biometric
  app lock via platform BiometricPrompt (AndroidX Biometric not in
  local cache; API 26-27 report unavailable, device-credential fallback
  always allowed, relock after 60 s background, default off, enabling
  and disabling both require auth), background alert/schedule toggles
  surfaced, about/version. Urdu toggle NOT shipped: UI strings are not
  extracted yet, so it would be half-translated; Settings says so.
- OTA (`data/OtaUpdater.kt`): repo is the single constant
  `OtaConfig.GITHUB_REPO = "Zorin16/FiberDeck"` (repo lands Batch 5;
  until then checks fail honestly with "no release found", never
  "up to date"). API latest + rate-limit redirect fallback, tag vs
  BuildConfig.VERSION_NAME compare, `FiberDeck-v<version>.apk` asset
  download with progress to cache, FileProvider install +
  REQUEST_INSTALL_PACKAGES handling. Manual check in Settings,
  automatic on launch throttled to 24 h, update dialog when found.
- Widget (`widget/FiberWidgetProvider.kt`): renders the app's last
  saved snapshot (internet, devices online, fiber Rx, updated/stale
  timestamp) and never logs in; app refreshes it after each snapshot;
  system period 30 min. QS tiles (`tile/FiberTileServices.kt`):
  dashboard tile + reboot tile that only opens the in-app reboot
  confirmation (pending through login), never reboots directly.
- Still to capture on device: whether any counter page exists on the
  plain HG8245 and its constructor/field order, ping binary presence,
  biometric prompt behaviour, widget/tile rendering, OTA against the
  real repo once Batch 5 publishes it.

## On-device login evidence (2026-12-30, plain HG8245)

- v1.0.0 direct token+POST: credentials "rejected" (same credentials
  work in browser). v1.0.2 stage diagnostics: **token stage HTTP
  404** — `/asp/GetRandCount.asp` does not exist on this firmware;
  the credential POST was never sent in v1.0.2.
- Old-panel scheme (HG8010H-era source, Marco d'Itri GPON talks):
  login page embeds `GetRandCnt()` nonce; JS sets
  `Cookie=rid=SHA256(cnt)+SHA256(username+cnt)+SHA256(SHA256(hex_md5(password))+cnt):Language:english:id=-1;path=/`
  (RndSecurityFormat = SHA-256 hex), then
  `window.location.replace('/login.cgi')` — a GET with only that
  cookie, no form fields, no token endpoint.
- v1.0.3 detects this from the fetched page (nonce + RndSecurityFormat
  + rid=) and replicates it; page-embedded token used if present;
  token-endpoint 404 / token-less page submits without token fields.
  Exactly one credential attempt per Connect tap in every mode.
  Login still unconfirmed until user retest of v1.0.3.
- v1.0.3 retest: rejected, detail proved cookie-rid path NOT taken
  (no markers found in fetched page/scripts; token-less form
  fallback). v1.0.4 broadens the hunt (redirect/frameset
  following, candidate paths, 8 prioritized scripts with
  correct relative resolution, marker variants, nonce
  endpoint) and adds copyable redacted login diagnostics.
  Login still unconfirmed until v1.0.4 retest.
- v1.0.4 diagnostics (user's plain HG8245, verbatim): `fetch / ->
  HTTP 200, 13775 bytes`, no page title, markers in `/`:
  GetRandCnt, txt_Username, txt_Password, hex_md5, base64encode,
  login.cgi; scripts `/js/md5.js` (hex_md5) and
  `/js/lib/jquery.min.js` (no markers); chosen NO_TOKEN_FORM;
  `submit POST /login.cgi -> HTTP 200, 455 bytes, shape:
  unrecognized`. Conclusion: login JS is inline, this is NOT the
  cookie-rid panel (no rid=/RndSecurityFormat markers anywhere),
  and the GetRandCnt nonce embedded in the page is the form token
  the submit must carry — token-less submit is rejected.
- v1.0.5 EMBEDDED_TOKEN_FORM: GetRandCnt nonce + txt_Username +
  login.cgi + base64encode (or an addParameter valued by the
  nonce/cnt variable) → POST form with the embedded nonce as the
  token field (`x.X_HW_Token` unless JS names another), field
  names / password transform (incl. base64-of-md5 order) / form
  action path+query parsed from the JS addParameter/setAction
  expressions. Diagnostics add scheme line (nonce found yes/no,
  token field, transform, action path, query keys only) and
  submit title/first-line kind; values never recorded. Exactly
  one credential attempt. Login unconfirmed until v1.0.5 retest;
  3 credential attempts consumed across versions — user must not
  retry until v1.0.5, then only once.
- v1.0.5 diagnostics (verbatim): same 13,775-byte `/` and markers,
  chosen NO_TOKEN_FORM, `scheme: GetRandCnt nonce not found, token
  field x.X_HW_Token, password transform BASE64, form action
  /login.cgi`, `submit POST /login.cgi -> HTTP 200, 455 bytes,
  shape: unrecognized, first line: html, title: Waiting...`.
  So the GetRandCnt definition on this firmware is not a plain
  return-literal (identical page size across fetches suggests a
  fixed-length nonce in some other shape), and the submit answer
  is a "Waiting..." interstitial, not a verdict page. No public
  capture of this exact variant found; documented HG8010H
  GetRandCnt is `return '<32hex>'` feeding cookie-rid, which this
  page's markers rule out.
- v1.0.6: nonce extraction broadened (return-variable, concat,
  numeric, hex_md5/base64encode-of-literal, arrow/window defs,
  rand/cnt/nonce assignments, hidden inputs); all script srcs
  listed fetched/skipped with reason (library bundles skipped,
  cap 12); diagnostics add GetRandCnt definition shape, inline
  function names, addParameter field names; nonce-salted password
  transforms detected from the PassWord expression; "Waiting..."
  submit responses are followed (refresh/JS/Location GETs, same
  session, /index.asp verification) before deciding success vs
  rejection; GetRandCnt present but nonce unreadable → no
  credential attempt sent at all (SchemeNotUnderstood +
  diagnostics), preserving lockout attempts. Exactly one attempt
  per tap otherwise. Login unconfirmed until v1.0.6 retest;
  4 credential attempts consumed — browser login first to reset
  the counter, then one Connect.
- v1.0.6 diagnostics (verbatim essentials): inline functions
  GetRandCnt, MD5, stModifyUserInfo, base64encode, isValidAscii,
  SetDivValue, setErrorStatus, base64decode, SubmitForm, LoadFrame,
  init, onHandleKeyDown, onChangeLanguage (+ md5 lib); scripts
  seen only /js/md5.js + jquery (skipped); addParameter fields:
  none; chosen NO_TOKEN_FORM; `GetRandCnt definition: return
  number len 4`; `no credential attempt sent (nonce unreadable)`.
  So GetRandCnt() returns a 4-digit number and the submit is built
  via SubmitForm/stModifyUserInfo/hidden fields, not addParameter.
- v1.0.7: numeric GetRandCnt return accepted verbatim (the
  length>=8 extraction guard was the bug); SubmitForm/
  stModifyUserInfo/SetDivValue assignments parsed for field
  names, token placement and password transform; diagnostics
  report nonce kind/len + field names, never values. Attempt
  protection, Waiting... follow+verify and one-attempt rule
  unchanged. Login unconfirmed until v1.0.7 retest.
- v1.0.7 retest diagnostics: token sent (EMBEDDED_TOKEN_FORM,
  4-digit nonce, BASE64 guessed) but still rejected; parsed fields
  only "DivErrPage" — the submit recipe had been guessed from
  defaults, not reconstructed. Waiting follow GET /index.asp ->
  empty reply. 5th credential attempt consumed.
- v1.0.8 (comprehensive, no more chunk releases): login recipe
  must be PROVEN from page JS before any credential attempt in
  embedded-token mode — username field, password field with
  determined transform expression, token placement, login.cgi
  action — parsed from addParameter, stModifyUserInfo
  (balanced-paren call site + constructor mapping), hidden-field
  assignments (getElementById/querySelector/jQuery .val()/form
  fields/bare with-block), and jQuery $.ajax/$.post object-literal
  data. Ambiguous recipe = SchemeNotUnderstood, ZERO submits, and
  diagnostics name form inputs, recipe fields+kinds, password
  expression shape, stModifyUserInfo params/props/call-arg kinds,
  SubmitForm call sequence and cookie names (never values).
  Waiting... follow uses the page's actual meta-refresh
  target/delay, retries an empty-reply GET once, then tries
  landing candidates (/index.asp, /html/index.asp, /, frame/menu).
  Post-login audit in the same release: old-panel flat candidate
  paths added for device info, WAN, optical, devices, Wi-Fi
  basic/advanced, parental, reboot, modify-password, MAC/IP
  filter, DHCP static/server and traffic counters; discovery
  harvests any quoted .asp string (menu JS arrays/onclick, not
  just href/src) from more seeds; defensive parser fallbacks
  (device rows by MAC+IP shape, device info/optical from
  st-constructors and bare dBm values). One-tap full diagnostics
  (Settings > About): login scheme + every feature page probe
  shape (path/code/size/title/constructors), redacted. Features
  the firmware lacks still degrade with honest reasons; no fake
  values. Login unconfirmed until v1.0.8 retest — browser login
  first, then exactly one Connect.

- v1.0.9 (2026-12-30): v1.0.8 gate worked (zero attempts).
  Diagnostics: form inputs ONLY txt_Username + txt_Password,
  stModifyUserInfo(domain,UserName,UserLevel) with no call site =
  display data, not the submit builder; no addParameter, no JS
  cookie assignment, recipe fields none, password expression
  unknown, SubmitForm validation-heavy (getElementById/split/
  parseInt/isValidAscii/alert/focus). Parser widened to every
  remaining submit construction: form element name/id/action/
  method/onsubmit + input name-vs-id-vs-type separately, plain-form
  recipe (named inputs + login.cgi action, password transform
  proven by element assignment), form.action assignments,
  form.submit() targets, location.href/window.location/
  location.replace URL string-build recipes (GET query submit),
  runtime-created hidden inputs (createElement + name/value),
  innerHTML/document.write hidden inputs, element-variable value
  assignments (var p = getElementById(...); p.value = expr), and
  button onclick handler names. Diagnostics now carry a REDACTED
  SubmitForm/LoadFrame/init skeleton (digit sequences len>=3 and
  long quoted strings masked; structure, identifiers, field
  names, paths, short literals preserved), the full SubmitForm
  call list, form shape, and interesting literals (cgi/asp/field
  names). One paste is enough to implement the exact recipe.
  Confidence gate unchanged: proven recipe or zero attempts.
  Login unconfirmed until v1.0.9 retest.

- v1.1.0 (2026-12-30): BREAKTHROUGH. v1.0.9 skeleton diagnostics
  (zero attempts sent) revealed the real mechanism — cookie-tid:
  SubmitForm expires the existing cookie, sets
  `Cookie=tid=MD5("" + cnt) + MD5(Username.value + cnt) +
  MD5(MD5(Password.value) + cnt) + ":" + "Language:" + Language +
  ":" + "id=-1;path=/"` where cnt = GetRandCnt() (4-digit number
  embedded in the page), disables the inputs, then
  `window.location.replace('/login.cgi')`. No form element, no
  POST, no token endpoint. MD5() is the page wrapper over
  hex_md5 (lowercase hex; parser checks for toUpperCase).
  Failure returns to the login page with LoginTimes > 0
  (LoadFrame/setErrorStatus). The app parses the cookie
  expression tree from the page JS and evaluates it exactly;
  unproven expression or unreadable nonce = zero attempts.
  The tid cookie is the session cookie: it stays in the jar for
  all feature requests and router Set-Cookie updates merge in.
  Skeleton masking bug fixed: regex matched across concatenated
  literals and masked the cookie expression as a 72-char string;
  literals are now tokenized and judged individually.
  Login unconfirmed until v1.1.0 retest.

- v1.2.0 (2026-12-30): LOGIN CONFIRMED on device with v1.1.0
  cookie-tid (dashboard opened, Devices online = 2 real).
  Authenticated probes confirmed the status pages:
  /html/status/deviceinfo.asp (10345B; ONTUserService, ONTInfo,
  stDeviceInfo), /html/status/waninfo.asp (38064B, "WAN
  Information"; PONPackageInfo, dhcpmainst, stLanHostInfo; table is
  document.write templates over CurrentWan.* — Status, IPv4IPAddress,
  ChangeLanguageWanStatus), /html/status/opticinfo.asp (7771B,
  "Optic information"; stOpticInfo), /html/status/userdevinfo.asp
  (12303B, "User Device Information"; USERDevice). /index.asp is a
  2242B frameset (title HUAWEI); only /refresh.asp had been
  harvested, so discovery now walks frame srcs recursively.
  Parsers: generic st-constructor definition->field mapping,
  CurrentWan property assignments/object literals, script-stripped
  label tables, displayability validation (raw JS fragments never
  shown), dBm/IP range validation. Diagnostics carry constructor
  definitions + redacted arg/property shapes + menu walk.
  Dashboard values unconfirmed until v1.2.0 retest.

## v1.3.0 confirmed shapes (V1R006C00S220, plain HG8245)

- `/html/status/opticinfo.asp`: `stOpticInfo(domain,transOpticPower,revOpticPower,voltage,temperature,bias,rfRxPower,rfOutputPower)`.
- `/html/status/waninfo.asp`: `dhcpmainst(domain,enable,_)`, `PONPackageInfo(_,PacketsSent,PacketsReceived)`, `stLanHostInfo(domain,ipaddr,subnetmask)`; no CurrentWan constructor in probes.
- `/html/status/userdevinfo.asp`: `USERDevice(Domain,IpAddr,MacAddr,Port,IpType,DevType,DevStatus,PortType,Time,HostName)`, `DHCPLeaseTime(Domain,IPAddress,MACAddress,LeaseTimeRemaining)`.
- `/index.asp` frameset walk found only `/refresh.asp` in v1.2.0; v1.3.0 also handles unquoted attributes and external menu scripts.
### V1R006 confirmed additions (2026-12-30 device diagnostics)

- Menu tree: `/js/asp/getMenuArray.asp` carries every feature page
  path; harvest it after login instead of guessing config paths
  (all wlanbasic/wlanadvanced/dhcpstatic/dhcpserver/parental/
  modifypassword guesses 404 on this firmware).
- WAN data lives in waninfo.asp's `/common/*.asp` script includes
  (`wan_list.asp`, `wan_address_acquire.asp`, `ont_state.asp`,
  `wan_ipv6_state.asp`, `feature_info.asp`,
  `wan_prefix_acquire.asp`); `MainDnss` is a JS array var.
- WLAN status `/html/status/wlaninfo.asp`:
  `stWlan(domain,enable,name,ssid,BeaconType,BasicEncrypt,BasicAuth,
  WPAEncrypt,WPAAuth,IEEE11iEncrypt,IEEE11iAuth,WPAand11iEncrypt,
  WPAand11iAuth,Channel)`, `stPacketInfo(domain,totalBytesSent,
  totalPacketsSent,totalBytesReceived,totalPacketsReceived)`,
  `stAssociatedDevice(domain,MAC)`. No password on this page.
- MAC filter `/html/security/macfilter.asp`:
  `stMacFilter(domain,MACAddress)`. IP incoming filter
  `/html/security/ipincoming.asp`: `stPortFilter`, `stFilterIn`.
  Reboot `/html/management/reset.asp` (webSubmitForm).
- Eth `/html/status/ethinfo.asp`:
  `LANStats(domain,txPackets,txBytes,rxPackets,rxBytes)`, `GEInfo`,
  `DHCPInfo`. Device info vars: `cpuUsed`, `memUsed`, `dev_uptime`.


## v1.5.0 session discipline (device evidence 2026-12-30)

- Confirmed V1R006 paths: status deviceinfo/waninfo/opticinfo/
  userdevinfo/ethinfo/wlaninfo, security macfilter/ipincoming,
  management reset/account, common wan_list and friends. These are
  hardcoded and cached per profile; guesses are only for unknown
  families, paced and budgeted.
- Session death shape: every path answers 404 with a 53-byte body
  (genuine missing pages answer 47 bytes), or bounces to the login
  page. Recovery is exactly one silent cookie-tid re-login plus one
  retry of the failed read; writes are never resent.
- Never probe-all automatically: the old single-threaded server
  loses the session under a request storm.

## 9. v1.6.0 device-block audit (unconfirmed until retest)

- V1R006 stFilterIn(Domain,Protocol,SourceIPStart,SourcePortStart,
  DestIPStart,DestPortStart,SourceIPEnd,SourcePortEnd,DestIPEnd,
  DestPortEnd); source range = LAN device, covering rules count.
  Rule writes now send every signature field (dest/ports default
  any, cloned from an existing rule when present).
- stPortFilter ipFilterInRight/ipFilterInPolicy: enable + blacklist
  policy are set whenever not read as on/blacklist (policy value
  from the page's own select options). Semantics still to confirm
  on device; read-back verdict recorded in diagnostics write log
  (field names only, no values).
- Block state for badges/toggles is read from macfilter/ipincoming
  on Devices load; "blocked" badge requires filter on (+blacklist
  for MAC), otherwise "listed — not confirmed on".

## 10. v1.7.0 page-recipe writes + action log (unconfirmed until retest)

- v1.6.0 evidence: MAC entry listed, filter off, device online,
  toggle ON, unblock reverted silently. Guessed enable/delete
  writes + reused page token across writes are the suspect class.
- Writes now parse the page's own submit recipe at runtime
  (webSubmitForm setAction template with {var} placeholders,
  addParameter fields + control ids, form control state, token
  field name). Confidence gate: unproven recipe sends nothing and
  names the missing pieces. Each write refetches the page first
  (fresh token). Block = add-entry stage, read-back, then
  enable+blacklist stage, read-back must show listed+on+blacklist.
  Unblock = page delete recipe with entry domain, read-back absent.
  IP filter same; verified IpFilterInRight toggle only as logged
  fallback when its config recipe is unproven.
- Toggle = effective state only (listed+on+blacklist / rule+on).
  Listed-but-off: toggle OFF, Activate primary, Remove secondary.
- Enable/mode reading prefers rendered control state and config-row
  fields; JS var fallback takes the last assignment and generic
  "Enable" only as a whole name (defaults/unrelated vars faked off).
- Persistent redacted action log + Settings Diagnostics health +
  share-sheet report (text + file). Redaction at record time and
  again on the whole report; capped 300 entries / 128 KB.
- Live log upload: POST redacted report to the user's Cloudflare
  Worker /log with x-write-key header, debounced 5 s after actions
  and on background, validated internet only, pending-flag retry
  queue. Endpoint single constant in LogUploadConfig (exact
  deployed Worker URL).

## Live dashboard stats (v1.8.0)

Download/upload Mbps + MB/s and packet totals/rates are counter
deltas from the confirmed counter pages only
(`/html/status/wlaninfo.asp` stPacketInfo, `/html/status/ethinfo.asp`
LANStats), polled ~2 s while the dashboard is visible/foreground and
stopped in background. 32-bit wrap is unwrapped; a counter reset
(reboot) yields no rate rather than a spike. Packet loss is NOT a
router value on this firmware: it is measured from ping probes
(internet 1.1.1.1 + gateway, one each per cycle, rolling 30-probe
window, sent vs replies). ICMP via `/system/bin/ping -c 1 -W 1` when
available, else TCP-connect timing; the method is labelled in the UI
and recorded in diagnostics with the counter source page/constructor.

## Live counters + health semantics (v1.9.0)

Counter discovery fallback order, confirmed pages only, paced
250 ms, one silent re-login on session expiry for discovery
reads, polling never re-logs in, writes never resent:
1. `/html/status/wlaninfo.asp` —
   `stPacketInfo(domain,totalBytesSent,totalPacketsSent,totalBytesReceived,totalPacketsReceived)`
2. `/html/status/ethinfo.asp` —
   `LANStats(domain,txPackets,txBytes,rxPackets,rxBytes)`
3. `/html/status/waninfo.asp` —
   `PONPackageInfo(_,PacketsSent,PacketsReceived)` (packets only;
   byte speed is unavailable from this source and is never
   estimated from packet counts)

Field mapping uses the constructor definition's `this.X`
assignments first (parameter names may be abbreviated), then the
confirmed positional orders above. Every discovery attempt is
logged to the action log: page, HTTP status, body bytes,
constructor names only, counters parsed, chosen source. Polling
re-reads byte-counter pages when any exist, else the
packets-only page. An empty discovery no longer disables live
counters for the session: re-entry re-probes (30 s guard).

Health semantics: a feature is WORKING only when its key values
are present — dashboard: internetUp known + (WAN IP or optical
Rx) + online-device count; Wi-Fi: SSID + channel; traffic: a
counter source chosen — otherwise FAILING with the missing field
names in the log reason. Presence details are booleans/counts
only (wanIp/gateway/dns/opticalRx/model/devicesOnline/
internetUp; ssidPresent/channelPresent/securityPresent/
enabledKnown/ssidCount). Dashboard-live summaries (first after
the counter probe completes, then ~30 s, and on stop) carry ping
avg ms, measured loss %, and gateway avg ms. The wlaninfo
status page is never a WLAN config page; a cached page that no
longer identifies itself is evicted and candidates are retried.


## v2.0.0 session verification (2026-12-30 log evidence)

- `/index.asp` frameset is served unauthenticated; never judge
  login success from it alone.
- Confirmed status pages (`/html/status/deviceinfo.asp` etc.)
  answer HTTP 404 with a 47-byte body when unauthenticated;
  53-byte 404 = dead session; 47 on unconfirmed paths = missing.
- Login verifies markers on deviceinfo/waninfo/userdevinfo,
  one silent re-login maximum, then honest failure.

## v2.2.0 fixes (2026-12-30 v2.1.0 log evidence)

- Android ICU regex rejects `\{`/`\}`/`\$` escapes the JVM accepts;
  use `[{]`/`[}]`/`[$]`. macBlock/macUnblock died on this.
- `/html/management/account.asp` is absent on V1R006 (404/47) and
  must never count as session expiry. 404 paths are negative-cached
  per session; tab visits do not re-probe them (211 requests → far
  fewer).
- No DHCP form page on this firmware: internet-block proceeds
  without a fixed-IP reservation, warning that the rule follows the
  current IP. Sent-but-unconfirmed reservation still hard-stops.
- MainDnss may be Array(...), ['..'], a comma string, or indexed
  assignments; all shapes parsed for DNS.
- Menu harvest reads bare .asp tokens too; advanced Wi-Fi values
  fall back to wlaninfo (channel/security/radio) read-only.
