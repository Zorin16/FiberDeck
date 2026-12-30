# FiberDeck 📶

[![Build](https://github.com/Zorin16/FiberDeck/actions/workflows/build.yml/badge.svg)](https://github.com/Zorin16/FiberDeck/actions/workflows/build.yml)
[![Latest release](https://img.shields.io/github/v/release/Zorin16/FiberDeck)](https://github.com/Zorin16/FiberDeck/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-green.svg)](#install)

**Control your Huawei HG8245 fiber router from a proper Material 3 app —
no clunky web panel, no cloud.**

FiberDeck talks to the router's own web panel over your home Wi-Fi, the same
way your browser does, and turns it into a fast, handcrafted Android app:
dashboard, connected devices, blocking, Wi-Fi control, guest network, QR
sharing, channel scan, reboot, speed/ping tests, widget and Quick Settings
tiles, and in-app updates.

Made by **Zayn Stark**.

> ⚠️ **Status — read this first.** v1.0.0 is the first release and a **test
> build**. It compiles clean, passes its unit tests, and is signed for OTA
> updates, but the router protocol was built from public HG-series panel
> documentation and **has not yet been confirmed against a real HG8245**.
> Every screen feature-detects the firmware: if a page or counter does not
> exist on your unit, FiberDeck says so honestly instead of inventing
> values. Router features count as working only after on-device testing.

## Scope: HG8245 only

FiberDeck is built for one router: the **Huawei HG8245** (plain model,
2.4 GHz only, old-style web panel at `192.168.100.1`, super-admin login
`telecomadmin`). Other Huawei ONTs share much of the panel protocol and may
partly work, but they are not the target and not tested. There is no 5 GHz
control because the hardware has no 5 GHz radio, no remote control from
mobile data (by design — the panel is never exposed to the internet), no
per-device browsing history (the router does not provide it), and no editing
of ISP PPPoE/VLAN settings or firmware upgrades from the app.

## Features

- **Login** — auto-detected gateway (editable), `telecomadmin` prefilled,
  password stored encrypted on the phone (Android Keystore), multiple router
  profiles, optional biometric app lock.
- **Dashboard** — internet status, WAN IP/gateway/DNS, router model and
  firmware, optical Rx/Tx power with a health gauge, connected-device count,
  uptime when the firmware exposes it.
- **Connected devices** — name, IP, MAC, Wi-Fi/LAN, online/offline,
  connected duration, MAC vendor lookup, custom name/icon saved in the app,
  search/sort, seen history recorded by the app, Wake-on-LAN, optional
  new-device notifications.
- **Two block modes** — MAC block (device is kicked off Wi-Fi) and, when the
  firmware exposes the IP filter, internet block (device stays connected to
  Wi-Fi but gets no internet), combined with a fixed-IP reservation so the
  rule sticks.
- **Wi-Fi control** — SSID name, password, on/off, channel, guest/second
  SSID, Wi-Fi QR code sharing, nearby-network channel scan with a
  best-channel suggestion.
- **Router tools** — reboot with reconnect wait, change the router login
  password, DHCP lease list, static IP reservation (fixed IP) per device.
- **Traffic** — live total bandwidth graph and daily/monthly usage history
  *if* the firmware exposes byte counters (see below), plus a speed test
  (download/upload) and ping test with graph.
- **Extras** — home-screen widget, Quick Settings tiles, Material You
  dynamic color with dark/light themes, polished animations, and in-app OTA
  updates from GitHub Releases (manual check in Settings + automatic).

Features the firmware may not expose (parental-control schedules, port
forwarding, DMZ, UPnP, DDNS, config backup, router logs, CPU/RAM) are
detected at runtime and shown as unavailable with the reason when absent.

## Honest limits of this firmware

- **Per-device data usage does not exist on the HG8245.** The firmware
  counts bytes per WAN connection, per SSID and per LAN port — never per
  phone sharing an SSID. FiberDeck will never fake a per-device number; at
  most it labels an SSID/port total when exactly one known device uses it.
  If your unit exposes no counters at all, the traffic screens say so and
  list what was checked.
- **One admin session at a time.** Logging in with FiberDeck ends any
  browser-panel session for that account, and vice versa. This is the
  router's rule, not an app bug.
- **Login lockout.** Repeated wrong passwords lock the panel login for a
  while (assume ~3 strikes / ~1 minute). FiberDeck makes exactly one login
  attempt per tap and never auto-retries your password — if login fails,
  check the password in the browser panel before trying again.
- **Home Wi-Fi only.** FiberDeck works only on your home network. There is
  no cloud account and no remote access, by design.
- **CGNAT:** if your ISP puts you behind CGNAT, port forwarding cannot work
  from the internet no matter what the app sets; FiberDeck warns about this
  when it detects it.

## Install

1. Download `FiberDeck-v1.0.0.apk` from the
   [latest release](https://github.com/Zorin16/FiberDeck/releases/latest).
2. Open it on your phone and allow "install unknown apps" for your browser
   or file manager if Android asks.
3. Join your home Wi-Fi, open FiberDeck, and log in with your router's
   `telecomadmin` password (the same one the web panel at
   `192.168.100.1` accepts).

Requires Android 8.0 (API 26) or newer.

## Updates (OTA)

FiberDeck updates itself: **Settings → Check for updates**, plus an
automatic check on launch (at most once a day). Updates come from this
repo's GitHub Releases and are signed with the same key as the installed
app, so they install over the top without losing your profiles or settings.

## Privacy

- Your router password is entered only in the app and stored **encrypted on
  your phone** (Android Keystore). It never leaves the phone except to log
  in to your own router on your home network.
- No cloud, no analytics, no accounts, no tracking. The only internet
  traffic FiberDeck makes is the update check against GitHub and, when you
  run it, the speed test.
- Wi-Fi passwords read from the router are shown only when you explicitly
  tap reveal, and are never logged or saved by the app.

## Building

Kotlin + Jetpack Compose (Material 3), minSdk 26, targetSdk 35. The panel
protocol notes — what is verified, what is inferred, and what still needs
on-device capture — live in [PROTOCOL.md](PROTOCOL.md); the feature spec is
in [SPEC.md](SPEC.md). Releases are built and signed by GitHub Actions on
`v*` tags; the signing keystore lives only in repository secrets.

## License

[MIT](LICENSE) © Zayn Stark
