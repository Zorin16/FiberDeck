# Changelog

All notable changes to FiberDeck are documented here. Versions follow the
GitHub Release tags (`v<versionName>`), which is also what the in-app OTA
updater compares against.

## [2.2.0] — 2026-12-30

Fix-all from the v2.1.0 live log (login/dashboard/Wi-Fi/traffic
live counters working). (1) macBlock/macUnblock died on an
Android-ICU-invalid regex escape (`\{([^}]+)}`); all `\{`/`\}`/`\$`
escapes replaced with character classes, plus a source-scanning
test compiling every Regex literal and rejecting Android-invalid
escapes. (2) ipBlock no longer hard-blocks when no DHCP form page
exists: reservation is best-effort, warns, and proceeds with the
rule on the current IP; DHCP/LAN menu keywords broadened.
(3) Session churn: account.asp 404 is "not present", never expiry;
404 paths are negative-cached per session and never re-probed.
(4) Router tab: actions load failure sets an unavailable state
instead of stuck "Checking…"; confirmed reset.asp counts for
reboot availability. (5) Menu harvest also reads bare .asp tokens;
WLAN/parental/DHCP identification keywords broadened; advanced
card shows wlaninfo channel/security/radio read-only when no
advanced page exists; app-side schedule Save always enabled when
valid with an explanatory hint. (6) DNS: MainDnss/DnsServerList
parsed in Array, bracket, string and indexed shapes (bracket form
previously never parsed). Channel scan outcomes are logged;
timeout falls back to cached results.

## [2.1.0] — 2026-12-30

Login regression deep audit (browser login works with the same
password; app v2.0.0 session-not-verified, status pages 404/47).
Git diff v1.4.0..HEAD: LoginScheme.kt zero diff (cookie-tid MD5
chain, hex case, cnt, Language, cookie format unchanged),
RouterHttp only cookieNames() added, CredentialStore only page
cache added, login attempt code unchanged except the v2.0.0
verify wrapper. So no login-code regression; likely single
admin session held by the browser panel / lockout counter.
Fixes: (1) exactly ONE credential attempt per Connect — v2.0.0
silent re-login removed (lockout safety), verify failure reports
with a log-out-of-browser hint; mid-session expiry still gets
its one re-login via loginLocked; (2) failed-connect diagnostics
(request log + session transitions, newest 60 requests) retained
in the uploaded report instead of "none yet". Golden cookie
construction test already covers the JS recipe.

## [2.0.0] — 2026-12-30

Session verification fix, from v1.9.0 live log evidence (Login OK,
Dashboard FAIL all values false, counter-probe wlaninfo/ethinfo/
waninfo all HTTP 404/47 bytes, ping fine). Root cause: login
success was judged from the index frameset, which this firmware
serves unauthenticated — a rejected/dead session looked like a
successful login and every confirmed status page then answered
the 47-byte unauthenticated 404. Audit vs v1.3.0: RouterHttp
(cookie jar, headers, pacing) unchanged; the false-positive
success check was the regression surface. Fixes: (1) login now
verifies on a real status page (deviceinfo/waninfo/userdevinfo
markers) with exactly one silent re-login on failure, then fails
honestly as bad credentials instead of an empty dashboard;
(2) 404/47 on a confirmed page is session expiry (47 on guessed
paths stays "not present"); (3) empty snapshot triggers one
re-login + reload before FAIL; (4) report now carries a redacted
panel request log (path/status/bytes/cookie names only), cookie
names, and session transitions. Tests: verify-relogin success,
persistent 404/47 honest failure, single attempt when verified,
cookie persistence + names-only logging.

## [1.9.0] — 2026-12-30

Live counters + honest health, from v1.8.0 device log evidence
(Login OK, Dashboard OK, Wi-Fi OK, Traffic FAIL
dashboard-live counterSource=none; user: nothing works except
login). Root causes fixed: (1) dashboard-live logged FAIL after
the first ping, before the counter probe had completed — it now
logs only after the first probe finishes (or a terminal status /
25 s timeout), with ping avg/loss + gateway avg, plus a summary
every ~30 s and on stop; (2) counter parsing mapped fields from
constructor parameter names only and dropped rows whose names
carried no counter meaning — it now uses the definition's
`this.X` assignments and falls through to the confirmed
positional orders (stPacketInfo bytes/packets, LANStats
txPackets/txBytes/rxPackets/rxBytes); (3) one empty discovery
disabled polling for the whole session — re-entry now re-probes
(30 s guard); (4) wlaninfo could be misidentified/cached as WLAN
Basic, blocking the Wi-Fi status fallback — status pages are
rejected as config pages, wrong cached pages are evicted, and
the fallback also runs when config pages parse to nothing.
Fallback chain in order: wlaninfo stPacketInfo, ethinfo
LANStats, waninfo PONPackageInfo (packets-only: packet rate
shown, byte speed unavailable, never invented), each discovery
attempt logged (page, HTTP status, body bytes, constructor
names only, counters parsed, chosen source). Health semantics:
Dashboard/Wi-Fi/Traffic log OK/WORKING only when key values are
present (dashboard: internetUp known + WAN IP or optical Rx +
device count; Wi-Fi: SSID + channel; traffic: counter source
chosen), else FAILING with missing field names; presence details
are booleans/counts only. Unconfirmed until on-device retest;
the uploaded log will verify per-source.

## [1.8.0] — 2026-12-30

Live dashboard stats, user request: download/upload speed in Mbps
(MB/s secondary, animated counters + sparkline), packets received/
sent totals with per-second rates, ping to the internet and to the
router (avg + jitter), and packet loss — all on the dashboard,
updating ~every 2 s while it is visible and stopping in background.
Speed/packets come from router counter deltas (wlaninfo stPacketInfo
/ ethinfo LANStats, confirmed paths only, wrap/reset handled, reset
never shown as a spike). The router does not report packet loss, so
loss is measured honestly from ping probes (sent vs replies, rolling
30-probe window; ICMP via /system/bin/ping when available, else
TCP-connect timing, method labelled in UI and diagnostics). Counter
source + ping method are logged to the action log and auto-uploaded
as before. Animations audit: tab/screen transitions, device detail,
settings and dialogs already animated; added animated dashboard
numbers, loading→content crossfade, card expand/collapse
(animateContentSize) and list-item animation on traffic counter
chips. Unconfirmed until on-device retest.

## [1.7.0] — 2026-12-30

MAC block effective-state fix plus automatic diagnostics. Device
evidence (v1.6.0): desktop listed in the MAC filter but filter off,
device still online, toggle ON, unblock reverted with no explanation.
Root cause class: guessed enable/delete writes were not the page's
own submits, and one page token was reused across writes. v1.7.0
parses each filter page's submit recipe at runtime (webSubmitForm
setAction/addParameter, form controls, SSID select, enable/policy
fields, token field — same proven approach as the cookie-tid login),
confidence-gates every write (ambiguous recipe = nothing sent, exact
missing pieces shown), refetches the page for a fresh token before
each write, and sequences block as add-entry then enable+blacklist
with read-back after each stage; unblock uses the page delete recipe
with the entry domain. Toggle semantics are now effective-state
only: ON only when listed + filter on + blacklist (IP: rule + filter
on); listed-but-off shows toggle OFF with Activate block primary and
Remove entry/rule secondary. Failed writes name the exact stage.
Also: persistent redacted action log (login, dashboard, block,
Wi-Fi, traffic, reboot, OTA; capped, no password/cookie/token/MAC/
IP/SSID/serial), Settings → Diagnostics with per-feature health
(working/failing/not tested), log viewer, Copy report and one-tap
Send to Muse via the Android share sheet (text + .txt file; no
server/token), inline Send report after any failed action, and
macfilter/ipincoming recipe summaries in diagnostics, and live
log auto-upload to the user's Cloudflare Worker (toggle default on,
debounced after actions + on background, validated internet only,
retry queue, last-sent time) at the deployed Worker endpoint. Unconfirmed
until retest on the desktop device; activating MAC block will
disconnect that device from Wi-Fi.

## [1.6.0] — 2026-12-30

Device block controls showed but did not work, and there was no way
to tell which device was blocked. Audit found: the IP rule write sent
only the source IP (dest/port/protocol fields unset, router dropped
or neutered it), rule parsing misread stFilterIn source/dest ranges
and mixed in USERDevice rows, block state only loaded on the detail
screen (list badges never populated), and enable/policy were only
set when read as off. v1.6.0: complete stFilterIn rule fields cloned
from the page signature/template, covering-range rule matching,
enable + blacklist policy set whenever not confirmed on, MAC/IP
state read on Devices load (light, confirmed pages only), list
badges (Wi-Fi blocked / Internet blocked / listed-not-confirmed),
detail toggles + "Router confirms" line with checked time reflecting
router state, fixed-IP reservation prompt before IP block, and a
redacted write-attempt record (page, field names, response
status/size, read-back verdict) in full diagnostics. Success still
requires read-back; unconfirmed until on-device retest on another
device.

## [1.5.0] — 2026-12-30

v1.4.0 device evidence: WAN IP/gateway/VLAN/PPPoE, CPU/memory/uptime
and fiber Rx all real, but the hero said "Internet is down", packet
rows vanished, Traffic claimed no counters, and device controls
claimed confirmed pages were not exposed. Root cause: probe-all on
Settings open hammered the old single-threaded panel, the session
died mid-probe (53-byte 404s), and identified pages were lost.
v1.5.0: paced panel requests with a hard probe budget, probing only
unknown families on explicit diagnostics copy (never on Settings
open), device-confirmed paths hardcoded and identified pages
persisted per router profile, 53-byte-404/login-page session-expiry
detection with exactly one silent re-login and one read retry,
WanPPP Connected/ONLINE status, PON packets/DNS/uptime retained
through enrichment, and Traffic reading the confirmed wlaninfo /
ethinfo counter pages directly with no candidate probing.

## [1.4.0] — 2026-12-30

v1.3.0 device test confirmed: Internet up, Fiber Rx -18.12 dBm
healthy, Tx/voltage/bias/temperature, packet counters, model and
ONT ONLINE all real. Still missing were Wi-Fi settings, WAN
IP/gateway/DNS/mask/VLAN/uptime/data, and the hero subtitle
contradicted "Internet is up". v1.4.0 wires everything the decisive
diagnostics revealed, in one release. Menu: discovery now fetches
/js/asp/getMenuArray.asp first and harvests every menu path, so
WLAN/DHCP/LAN/security/management config pages come from the
router's own menu instead of guessed candidates. WAN: the
/common/*.asp script includes of waninfo.asp (wan_list,
wan_address_acquire, ont_state, …) are fetched and parsed, and
their IP/gateway/DNS/VLAN/uptime/byte fields enrich the
dhcpmainst connection; MainDnss arrays parse as DNS. Wi-Fi: the
confirmed /html/status/wlaninfo.asp stWlan rows now render SSID,
enable, channel and security read-only even before the config
page is identified (edits still require the menu config page;
password is not on the status page, so QR says so honestly).
Traffic: stPacketInfo byte counters and LANStats parse for live
bandwidth and totals. Block: /html/security/macfilter.asp with
stMacFilter rows is identified as this firmware's MAC filter;
IP-incoming filter and reboot pages were already identified and
their write paths unchanged (read-back verified, never resent).
Device info: cpuUsed/memUsed/dev_uptime vars parse. Diagnostics:
menu paths, common-script shapes and all feature families in one
redacted report. Login untouched, exactly one credential attempt.

## [1.3.0] — 2026-12-30

v1.2.0 device test: model HG8245, hardware/software versions, ONT
registration ONLINE and 2 devices all read correctly; WAN, optical
and Wi-Fi still unreadable, menu discovery found 1 page, and the
full diagnostics contained no Wi-Fi probes. v1.3.0 fixes all of it
in one release, from the exact diagnostic shapes. Optical: the
V1R006 field names are transOpticPower/revOpticPower, which the
parser's pick list did not contain — now parsed by name with a
positional fallback (voltage/temperature/bias included). WAN: the
confirmed waninfo.asp shape is dhcpmainst(domain,enable) +
PONPackageInfo(packets) + stLanHostInfo — enable=1 on an INTERNET
domain now yields Connected with packet counters (the LAN host
address is never mislabelled as the WAN IP), any-constructor WAN
records and external script bodies are parsed, and ONT ONLINE
alone is enough to report internet up instead of "unknown". Menu
discovery: unquoted frame/href attributes, external menu scripts,
more seeds (top/left/main/home/frame/menu variants), deeper walk.
Wi-Fi/DHCP/filters/reboot/password/traffic candidate families now
include amp/ssmp/security/management paths. Diagnostics: the
report refreshes after every tab load (it previously only updated
on connect/refresh, which is why Wi-Fi probes were missing), and
opening Settings probes every feature family once with redacted
def/call shapes including script sources and variable names — one
paste is decisive. Exact-shape fixture tests for opticinfo,
waninfo and USERDevice. No fake values; features unconfirmed
until retest.

## [1.2.0] — 2026-12-30

Login confirmed on device with v1.1.0 (dashboard opened, 2 devices
online). v1.2.0 fixes every dashboard parser in one release. The
panel builds its tables with document.write JS templates, and the
old label parser was surfacing those raw fragments
(`'+ChangeLanguageWanStatus(CurrentWan.Status)+'`) as values and
reporting "Internet is down". Now: a generic st-constructor parser
reads `function stX(a,b){this.A=a}` definitions and maps call
arguments to exact field names (stDeviceInfo/ONTInfo model, serial,
hardware/software; stOpticInfo Rx/Tx dBm, voltage, bias,
temperature with range validation; USERDevice name/IP/MAC/link/
status/duration); WAN state comes from CurrentWan property
assignments and object literals (status, IPv4, gateway, DNS, mask,
VLAN/priority, address mode, uptime, byte counters) so internet
status is real; label tables strip scripts first and every value
passes a displayability check that rejects JS template fragments —
raw code can never reach the UI. Confirmed status paths
(/html/status/deviceinfo.asp, waninfo.asp, opticinfo.asp,
userdevinfo.asp) are tried first. Menu discovery now walks the
/index.asp frameset recursively (frame srcs, depth 3, bounded),
harvests all .asp links, identifies feature pages (Wi-Fi, DHCP,
MAC/IP filter, reboot, password, traffic) by path, and caches the
map for the session; all tabs use discovered pages before static
guesses. Full diagnostics now include, per loaded page, constructor
definitions, redacted argument shapes (type/length, safe enums
only) and property shapes, plus the menu walk — one paste is
decisive for any remaining feature. No fake values; unparsed
features keep honest unavailable reasons. Features unconfirmed
until retest.

## [1.1.0] — 2026-12-30

Breakthrough: the v1.0.9 redacted SubmitForm skeleton revealed the
actual login mechanism of this plain HG8245 — cookie-tid. There is
no form submit at all: SubmitForm expires the old cookie, sets
`Cookie=tid=MD5("" + cnt) + MD5(username + cnt) +
MD5(MD5(password) + cnt) + ":Language:" + Language +
":id=-1;path=/"` (cnt = the page-embedded GetRandCnt() value),
then navigates GET /login.cgi. v1.1.0 parses that cookie
expression tree exactly from the page JS (concatenation order,
separators, MD5 nesting, cnt placement, Language value), evaluates
it with the entered credentials, and makes exactly one
credential-bearing GET. The tid cookie stays in the session jar
for every feature request, with router Set-Cookie updates merged
in. Confidence gate unchanged: expression not fully proven, or
nonce unreadable, means NO attempt is sent. Skeleton masking is
fixed: literals are tokenized properly, so code expressions are
never again masked as one long string (the v1.0.9 masking bug ate
the cookie line). Login success handling follows same-host
redirects and Waiting... interstitials and verifies ambiguous
landings; a returned login form (txt_Password/LoginTimes) is a
rejection. Login unconfirmed until retest — browser login first,
then exactly one Connect.

## [1.0.9] — 2026-12-30

Login, ending the guessing in one release. v1.0.8's confidence
gate worked (no credential attempt sent); its diagnostics proved
the form has only txt_Username + txt_Password inputs and
stModifyUserInfo is display data, not the submit builder. v1.0.9
parses every remaining submit construction: form attributes and
input name/id/type separately, plain-form recipes, form.action
assignments, form.submit() targets, location.href URL-build
recipes (GET query submit), runtime-created and innerHTML hidden
inputs, element-variable password assignments, and onclick
handlers. Diagnostics now include a redacted SubmitForm skeleton
(nonce digits and long strings masked, structure preserved), the
full call list, form shape, and interesting literals — one paste
contains enough to implement the exact recipe. Confidence gate
unchanged: proven recipe or zero attempts.

## [1.0.8] — 2026-12-30

One comprehensive release instead of chunk-by-chunk guessing.
Login: v1.0.7 sent the 4-digit GetRandCnt token but with a recipe
guessed from defaults (parsed fields were only "DivErrPage") and
was still rejected. v1.0.8 reconstructs the submit recipe from
the page JS itself — addParameter, stModifyUserInfo constructor
mapping + balanced-paren call site, hidden-field assignments
(getElementById/querySelector/jQuery .val()/form fields), and
jQuery $.ajax/$.post object-literal data — and submits exactly
those fields in that order. If username field, password
transform expression, token placement or login action cannot be
proven from the page, NO credential attempt is sent (attempt
protection) and diagnostics name exactly what is missing: form
inputs, recipe fields, password expression shape,
stModifyUserInfo shape, SubmitForm calls, cookie names — never
values. Waiting... follow now uses the page's real refresh
target/delay, retries an empty-reply GET once, and tries landing
candidates before deciding. Beyond login, every post-login
feature was audited for this old-panel family in the same
release: old-style candidate paths for dashboard/device info,
WAN, optical, connected devices, Wi-Fi, guest/parental, DHCP,
MAC/IP filter, reboot, modify-password and traffic counters;
menu discovery harvests any quoted .asp path; defensive parser
fallbacks for st-constructor pages. Settings > About adds
one-tap Copy full diagnostics (login scheme + every feature
page probe shape, redacted). Exactly one credential attempt,
honest unavailable reasons, no fake values. Login unconfirmed
until retest — browser login first, then one Connect.

## [1.0.7] — 2026-12-30

v1.0.6 diagnostics breakthrough: attempt protection worked — no
credential attempt was sent. The page's inline functions include
SubmitForm, stModifyUserInfo and SetDivValue; addParameter fields:
none; and `GetRandCnt definition: return number len 4`. So this
firmware's GetRandCnt() returns a 4-digit NUMBER, which v1.0.6
extraction rejected with a length>=8 guard. v1.0.7 accepts a
numeric (or any) value the GetRandCnt definition itself returns,
verbatim as a string, and parses SubmitForm/stModifyUserInfo
submit construction (constructor this.<Field> mapping,
getElementById/form hidden-field .value assignments, SetDivValue)
for field names, token placement and password transform instead
of relying on addParameter alone. Diagnostics scheme line now
reports nonce kind/length and parsed field names (never values).
Waiting... follow+verify, sequential/close/timeouts and exactly
one credential attempt unchanged; unreadable nonce still sends
nothing. Login unconfirmed until retest — browser login first to
reset the counter, then one Connect.

## [1.0.6] — 2026-12-30

v1.0.5 diagnostics from the user's plain HG8245: same 13,775-byte
`/` with GetRandCnt/txt_Username/txt_Password/hex_md5/base64encode/
login.cgi markers, but "GetRandCnt nonce not found" — the nonce
definition is not a plain return-literal, so NO_TOKEN_FORM ran
again and the submit answered 455 bytes titled "Waiting...".
Research found no public capture of this exact page variant (the
documented HG8010H GetRandCnt is a plain return-literal feeding
the cookie-rid scheme, whose markers this page lacks), so v1.0.6
broadens extraction instead of guessing: return-variable (body or
page/script assignment), concatenated literals, numeric literal,
hex_md5/base64encode of a literal, arrow/window definitions, any
rand/cnt/nonce-named assignment, hidden inputs; all script srcs
listed in diagnostics (fetched/skipped with reason, library
bundles skipped, cap 12); diagnostics add GetRandCnt definition
shape, inline function names, and addParameter field names.
Nonce-salted password transforms (`base64encode(hex_md5(pwd)+cnt)`
etc.) are detected from the PassWord expression. A "Waiting..."
submit response is now followed (meta-refresh/JS/Location GETs,
same session, then /index.asp verification) instead of declared
rejected. If GetRandCnt is present but its nonce still cannot be
read, NO credential attempt is sent — diagnostics name the shape
instead of burning a lockout attempt. Still exactly one attempt
per tap; login unconfirmed until retest (4 attempts consumed —
browser login first, then one Connect).

## [1.0.5] — 2026-12-30

v1.0.4 diagnostics from the user's actual plain HG8245 settled the
variant: login JS is inline in `/` (13,775 bytes) with markers
`GetRandCnt`, `txt_Username`, `txt_Password`, `hex_md5`,
`base64encode`, `login.cgi`; external scripts are only
`/js/md5.js` and `/js/lib/jquery.min.js`; there are NO `rid=` or
`RndSecurityFormat` markers, so this is not the cookie-rid panel,
and the token endpoint 404s (v1.0.2). v1.0.4 still chose
NO_TOKEN_FORM and the token-less submit was rejected (455-byte
unrecognized response). v1.0.5 adds EMBEDDED_TOKEN_FORM: when the
page carries a `GetRandCnt()` nonce with that marker set (or an
addParameter whose value is the nonce/cnt variable), the embedded
nonce rides the form submit as the token field (`x.X_HW_Token`
unless the JS names another). Field names, the password transform
(including `base64encode(hex_md5(...))` order), and the form
action path+query are now parsed from the JS addParameter/setAction
expressions instead of guessed. Diagnostics gained a scheme line
(nonce found yes/no — never the value, token field, transform,
action path, query keys only) and submit title/first-line kind.
Still exactly one credential attempt per tap. Router login remains
to be confirmed on device.

## [1.0.4] — 2026-12-30

v1.0.3 on-device result: login still rejected, and the error detail
proved the cookie-rid path was never taken — detection found no
nonce/rid markers in what it fetched and fell back to a token-less
form submit. Audit found why it could miss: only `/` and
`/login.asp` were fetched (no redirect/frameset following), at most
3 scripts in tag order with relative srcs wrongly rooted, and
cookie-rid mode required nonce + `RndSecurityFormat` + `rid=` all
together. v1.0.4 follows redirects/meta-refresh/frameset stubs to
the real login page, tries candidate login paths, fetches up to 8
scripts (login/security names first, srcs resolved against the page
directory), accepts marker variants (nonce assignment/hidden field/
nonce endpoint, rid hint in any fetched script), and adds a
"Copy login diagnostics" button on the login error: fetched paths,
HTTP codes, byte sizes, page title, markers found, chosen mode and
submit shape — never username, password, cookies, nonce or hashes.
Still exactly one credential attempt per tap. Router login remains
to be confirmed on device.

## [1.0.3] — 2026-12-30

Decisive on-device evidence from v1.0.2: the token endpoint
`/asp/GetRandCount.asp` returns HTTP 404 on the plain HG8245 — this
old firmware has no token endpoint at all. Research (HG8010H-era
panel source) shows the old login instead embeds a nonce in the
login page (`GetRandCnt()`), builds a
`Cookie=rid=<SHA-256 chain over nonce/username/md5(password)>:Language:english:id=-1`
cookie in JavaScript, and navigates GET `/login.cgi`. FiberDeck now
detects that scheme from the fetched login page and logs in exactly
that way; a page-embedded token is used when present, and a token
404 or token-less page submits the form without token fields rather
than failing. Still exactly one credential attempt per tap. Router
login remains to be confirmed on device.

## [1.0.2] — 2026-12-30

Login resilience after the v1.0.1 on-device test: the panel answered
the browser fine but the app reported "did not answer", so the
pre-login page/script fetching was hanging or resetting on the old
single-threaded web server. Pre-login requests are now strictly
sequential with `Connection: close`, short bounded timeouts and an
overall response deadline; at most three scripts are fetched and any
failure is non-fatal, falling back to the direct token+submit flow
with the browser-flow improvements kept. Still exactly one credential
attempt per tap. Errors now name the failed step (login page load /
token / login submit) and failure kind, so a screenshot pinpoints the
stage. Router login remains to be confirmed on device.

## [1.0.1] — 2026-12-30

Login fix after the first on-device test: the plain HG8245 rejected
correct credentials (the same ones that work in the browser panel)
because the app skipped the browser's opening steps. FiberDeck now
loads the panel login page first, reads how its own JavaScript
transforms the password, carries the pre-login cookie on the login
submit, and paces the token submit like the browser flow — still
exactly one login attempt per tap, never auto-retried. Router login
remains to be re-confirmed on device.

## [1.0.0] — 2026-12-30

First release. Made by Zayn Stark.

A Material 3 control app for the Huawei HG8245 (plain model, 2.4 GHz,
panel at 192.168.100.1), talking to the router's own web panel over home
Wi-Fi. No cloud, no remote access; the router password stays encrypted on
the phone.

**Test-build status:** this release compiles clean and passes its unit
tests, and it is signed for in-app OTA updates — but the router protocol
was built from public HG-series panel documentation and has not yet been
confirmed against a real HG8245. Screens feature-detect the firmware and
show honest "unavailable" states instead of invented values. Router
features count as working only after on-device testing.

### Added
- Login with auto-detected gateway, encrypted password storage, multiple
  router profiles, and optional biometric app lock. One login attempt per
  tap — never auto-retried, because the panel locks out after repeated
  wrong passwords. Logging in ends any browser-panel session (the router
  allows one admin session at a time).
- Dashboard: internet status, WAN IP/gateway/DNS, model/firmware, optical
  Rx/Tx power with health gauge, connected-device count, uptime if exposed.
- Connected devices: name/IP/MAC, Wi-Fi/LAN, online state, duration, MAC
  vendor, custom name/icon, search/sort, app-recorded seen history,
  Wake-on-LAN, opt-in new-device notifications.
- Blocking, both modes: WLAN MAC block (device leaves Wi-Fi) and IP-filter
  internet block (device stays connected, no internet) with a fixed-IP
  reservation so the rule sticks — each shown only when the firmware
  exposes it, with read-back confirmation.
- Wi-Fi control: SSID, password, radio on/off, channel, guest/second SSID,
  QR-code sharing, nearby channel scan with best-channel suggestion.
- Router tools: reboot with reconnect wait, login-password change verified
  by re-login, DHCP leases, static IP reservations.
- Traffic: live bandwidth graph and usage history from real firmware byte
  counters when they exist — per-device usage does not exist on this
  firmware and is never faked — plus speed test and ping test with graph.
- Home-screen widget, Quick Settings tiles, Material You theming, and
  in-app OTA updates from GitHub Releases.
