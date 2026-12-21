> [!CAUTION]
> From 2027, Google wants Android phones to install only apps from developers registered with it, even outside the Play Store. **[Keep Android Open](https://keepandroidopen.org/)**

<div align="center">

<img src="assets/orcahandy.svg" width="140" height="140" alt="OrcaHandy">

# OrcaHandy

### Your Bambu Lab printer, in your pocket, on your terms

[![licence](https://img.shields.io/badge/licence-GPL--3.0-0a7db0?labelColor=1b1f24)](LICENSE)
[![android](https://img.shields.io/badge/android-9%2B-0a7db0?labelColor=1b1f24)](#good-to-know)
[![keep android open](https://img.shields.io/badge/keep%20android-open-c62828?labelColor=1b1f24)](https://keepandroidopen.org/)

[Download](#download) · [Features](#features) · [How it works](#how-it-works) · [Good to know](#good-to-know) · [Roadmap](#roadmap) · [Building](#building) · [Contributors](#contributors)

</div>

OrcaHandy is a free, open-source Android app for Bambu Lab 3D printers. It shows your printers live, lets you control them and tells you when a print is done, over your home network or through your Bambu account from anywhere. Your printer stays in cloud mode: no Developer Mode, no giving up Bambu Handy or MakerWorld. No ads, no tracking, no bullshit.

<p align="center">
  <img src="assets/screenshots/printers.jpg" width="160" alt="The printer list: one printing at 42 %, one idle">
  <img src="assets/screenshots/printer-printing.jpg" width="160" alt="A printer's page while printing: progress, temperatures, fans, speed and light">
  <img src="assets/screenshots/spools.jpg" width="160" alt="Your spools by the gram, in the printer and on the shelf">
  <img src="assets/screenshots/makerworld.jpg" width="160" alt="MakerWorld's For you, in OrcaHandy's own screens">
</p>

> **Not made by Bambu Lab.** OrcaHandy is my own hobby project. It isn't affiliated with or endorsed by Bambu Lab, and it doesn't include any of their software: see [How it works](#how-it-works).

## Download

I'm getting the first release ready. It'll be on the [releases page](https://github.com/ItzSkyeYT/OrcaHandy/releases), and you can use [Obtainium](https://github.com/ImranR98/Obtainium) for one-tap updates. F-Droid comes later.

You'll need Android 9 or newer. Bambu Cloud needs a 64-bit ARM phone (almost every phone from the last few years).

## Features

<table>
<tr>
<td width="50%" valign="top">

**Your printers, live**

- Progress, finish time, layers, temperatures and what the printer is doing, as it happens
- Several printers side by side, on a phone, a tablet or in landscape
- A notification when a print finishes, fails, pauses or needs you, a progress chip on Android 16, and a weekly summary
- Widgets and quick settings tiles

</td>
<td width="50%" valign="top">

**Control, with the printer left in cloud mode**

- Pause, resume, stop, heaters, the chamber light, fans and print speed
- Move and home the head and bed while it's idle
- Bed levelling, vibration and motor noise calibration, cooling or heating mode
- No Developer Mode: commands are signed by Bambu's own network plugin, as in Bambu Studio and OrcaSlicer

</td>
</tr>
<tr>
<td valign="top">

**Cameras and timelapses**

- The printer's live view at the top of its page, fullscreen with zoom
- Snapshots and clips, saved where you choose
- Your own IP cameras next to your printers, and a camera wall
- Each print's timelapse from the printer and from your Cams, brought to your phone at home or away: keep the one you like

</td>
<td valign="top">

**OrcaHandy Cam**

- Turns a spare phone into a printer camera, paired with a QR code
- Every lens, smooth zoom, focus, exposure and the torch, from OrcaHandy
- Away from home without a VPN: peer to peer, encrypted end to end
- Timelapses up to 4K, and motion alerts with a picture

</td>
</tr>
<tr>
<td valign="top">

**AMS and spools**

- The AMS drawn in 3D, every spool in its colour with what's left on it
- Load and unload, and read a roll's tag with the phone (NFC)
- Every spool by the gram, in the AMS or on the shelf
- A warning before a print that won't fit, and when a spool runs low

</td>
<td valign="top">

**A slicer on the phone**

- OrcaSlicer's own engine, offline
- STL, OBJ and 3MF projects, their plates and colours kept
- Arrange, rotate, scale and lay on a face; a spool for each part
- The designer's settings kept, and what you change shown in orange
- Every layer, before you print

</td>
</tr>
<tr>
<td valign="top">

**Start prints** (experimental)

- From the printer's storage, the phone, the slicer or MakerWorld
- Pick the plate from its pictures and match each colour to a spool
- Levelling, flow calibration and the printer's own timelapse
- Away from home, through Bambu Cloud

</td>
<td valign="top">

**MakerWorld**

- Models, designers and collections, in OrcaHandy's own screens
- Likes, saves and comments: reply, like, post with pictures
- "For you" worked out on your phone, not by MakerWorld
- A print profile opens in the slicer, or prints as published

</td>
</tr>
<tr>
<td valign="top">

**Files and history**

- Your models, slices and timelapses, on the phone and on the printer
- Every print with its timelapse, its filaments and grams to the tenth
- Stats: hours printed, filament used, how many finished

</td>
<td valign="top">

**Yours, and private**

- Sign in on Bambu's own page: OrcaHandy never sees your password
- Access codes stored encrypted, each printer's certificate pinned
- No ads, no analytics, no OrcaHandy account to make
- Material You colours, light, dark or pure black

</td>
</tr>
</table>

## How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: light)" srcset="assets/how-it-works-light.png">
    <img src="assets/how-it-works-dark.png" width="520" alt="OrcaHandy on your phone talks to your printer directly at home (MQTT over TLS). From anywhere it goes through Bambu's network plugin, unmodified in an emulator, which signs the commands for Bambu Cloud. OrcaHandy Cam, on a spare phone, films the printer and reaches OrcaHandy peer to peer, encrypted.">
  </picture>
</p>

**At home**, OrcaHandy talks to your printer directly, over your network with its access code (MQTT over TLS), the way OrcaSlicer's LAN mode does.

**From anywhere**, it goes through your Bambu account. Printers in cloud mode only take commands signed by Bambu's own software, so the first time you sign in, OrcaHandy downloads Bambu's official network plugin from Bambu (the Linux build OrcaSlicer uses), checks it, and runs it **unmodified** in an x86-64 emulator ([QEMU](https://www.qemu.org/)) inside the app. The plugin signs in and signs the commands; OrcaHandy only asks it for a short list of actions.

**The Cam** films the printer from a spare phone. OrcaHandy reaches it on your Wi-Fi, or from anywhere peer to peer (WebRTC): public relays only pass the connection's setup, sealed with the Cam's own key.

**The slicer** is OrcaSlicer's engine, built for your phone's own processor. It runs on the phone, offline.

What OrcaHandy never does: bundle or redistribute Bambu's plugin, change it, look into its memory, pull keys out of it, or send raw commands.

## Good to know

- **First sign-in downloads about 21 MB** from Bambu (the plugin). It's checked before use and kept on the phone.
- **The emulator costs some memory and battery** while you're signed in. When the app is closed it keeps watching only while one of your printers is printing.
- **I test it on a P2S.** Other Bambu printers speak the same language and should work, but the P1 and A1 cameras use a different stream I don't support yet. If you have one, I'd love to hear how it goes.
- **Accounts on Bambu's China servers** aren't supported yet.
- **What else it talks to.** Signed out, OrcaHandy talks to printers on your network, to MakerWorld while its tab is open, to Bambu for its printers' message texts (once a month) and Bambu's wiki when you tap "What it means", and, for an OrcaHandy Cam away from home, to public relays that pass the connection's setup sealed with the Cam's own key. It also reads a small file on GitHub, so I can switch the MakerWorld features off for everyone if MakerWorld ever asks me to. Signed in, Bambu's plugin talks to Bambu, as Bambu Studio does. Nothing else: no ads, no analytics.

## Roadmap

What I'm working on, roughly in order. `[x]` is done, `[~]` is built and I'm testing it, `[ ]` is still to do. No dates, and my plans can change. Got an idea? Open a [GitHub issue](https://github.com/ItzSkyeYT/OrcaHandy/issues/new/choose).

<details>
<summary><b>1.0: the first OrcaHandy</b></summary>

`[x]` Bambu Cloud sign-in through Bambu's own page, with the official plugin under emulation\
`[x]` Live status and signed controls with Developer Mode off\
`[x]` Printers on the local network, encrypted access codes, pinned certificates\
`[x]` Account printers: rename, connect locally, hide; local or cloud shown on every card\
`[x]` Your real profile picture; back to the app by itself after Google sign-in\
`[x]` Live camera over the local network

</details>

<details>
<summary><b>1.1: camera</b></summary>

`[x]` Live view straight from the printer at home (RTSPS)\
`[~]` The camera away from home through Bambu Cloud, as an opt-in (Bambu only hands it to its own apps)\
`[x]` Starts by itself on Wi-Fi (or everywhere, your call)\
`[x]` Fullscreen and pinch to zoom\
`[x]` Snapshots and video clips, saved where you choose\
`[~]` Timelapses: the printer's own video and each OrcaHandy Cam's, brought to your phone at home or away; keep the one you like\
`[x]` The chamber light, right on the camera\
`[x]` IP cameras next to your printers, in groups, with a camera wall

</details>

<details>
<summary><b>Next: OrcaHandy Cam</b></summary>

`[x]` A separate app that turns any phone into your printer's camera, paired with OrcaHandy by a QR code\
`[x]` Every lens, smooth zoom across them, exposure, focus, torch and white balance, controlled from OrcaHandy\
`[x]` Sharp H.264 for OrcaHandy, a web page for any browser and OrcaSlicer, snapshots\
`[x]` Away from home without a VPN (peer to peer), or through Tailscale\
`[~]` Adapts by itself to heat, battery, mobile data and the number of viewers\
`[~]` Its battery, heat and picture quality shown in OrcaHandy, a charger that can't keep up included\
`[~]` Cam's own screen in OrcaHandy's look, with first-run set-up steps\
`[~]` Motion alerts with a picture; its own timelapse from each lens, focus held on the plate, with the printer's video copied alongside

</details>

<details>
<summary><b>1.2: controls</b></summary>

`[x]` Chamber light\
`[x]` Fans: the ones your printer has, named the way Bambu names them\
`[x]` Print speed: silent, standard, sport, ludicrous\
`[x]` Move and home the axes, only while idle and confirmed\
`[~]` Load and unload filament, AMS slots, drawn as the printer's own screen draws them\
`[~]` Bed levelling, vibration compensation and motor noise calibration from the phone\
`[~]` Cooling or heating mode by hand, and the printer's own video recording on or off

</details>

<details>
<summary><b>1.3: filament tracking</b></summary>

`[~]` Your spools, with what's really left on each (on the shelf too, added by hand)\
`[~]` Exact usage from the print file itself, even for prints started in OrcaSlicer or Bambu Studio\
`[~]` Failed or cancelled prints counted by the layers actually printed (from the print's own G-code, on printers added by IP)\
`[~]` New spools typed in, weighed on a kitchen scale, or read from their NFC tag or their label\
`[~]` A warning before a print that won't fit the spool, and when a spool runs low

</details>

<details>
<summary><b>After 1.3</b></summary>

`[~]` A full slicer on the phone, offline, with OrcaSlicer's engine: every setting, model tools, AMS and colour painting, and your desktop presets brought over in a tap\
`[~]` Files on the printer and starting prints, with plate, AMS mapping, levelling and timelapse options\
`[~]` A print queue: the next print one tap away when one finishes\
`[~]` Smarter alerts: paused or error, first layer done, heating done, almost done, bed cooled, spool running low, a weekly summary, quiet hours\
`[~]` Home screen widgets, quick settings tiles, and the Android 16 progress chip\
`[x]` Share a print's progress as a picture\
`[~]` Settings for everything: Material You colours and pure black are in; accents, shapes, text size and more are next\
`[ ]` A short welcome: cloud or local only, your main printer, your theme\
`[ ]` Your printers your way: colours, order, pins, groups, per-printer alerts and card contents\
`[~]` MakerWorld in OrcaHandy's own screens: search, designers, collections, comments, a private For you, and print profiles opened in the slicer or printed as published\
`[ ]` Other model sites next to MakerWorld (Printables, Thingiverse, MyMiniFactory, Cults3D...)\
`[~]` Print history, from your account and the phone's own notes, with each print's timelapse\
`[~]` Error codes explained: "What it means" opens Bambu's wiki page for the code and your printer's model\
`[~]` Report a problem: the app's own log, copied or shared as a file\
`[ ]` A flow calibration you can start on its own (today it runs at the start of a print), and nozzle offset calibration for two-nozzle printers\
`[ ]` Spoolman sync, if you run a Spoolman server\
`[ ]` Update checks, and an encrypted export to a new phone\
`[ ]` Several Bambu accounts\
`[ ]` Home Assistant, both ways: your switches and plugs in OrcaHandy (the printer's smart plug on its page), and OrcaHandy Cam, its motion alerts and your spools in Home Assistant\
`[~]` OrcaHandy on iPhone, as an app to sideload for now\
`[ ]` A way for other apps on your phone to read your printers' status, only after you approve each one

</details>

## Translations

OrcaHandy is in English for now, and I'm making it translatable. If you'd like to translate it, pull requests are welcome; see [CONTRIBUTING](.github/CONTRIBUTING.md).

## Building

```bash
git clone https://github.com/ItzSkyeYT/OrcaHandy.git
cd OrcaHandy
./gradlew :app:assembleDebug
```

JDK 17 or newer and an Android SDK with platform 37. That build has everything except Bambu Cloud and the slicer's engine. The emulator bundle (QEMU built with the NDK, plus an x86-64 guest) is passed to Gradle with `-Porcahandy.emulatorDir=<folder>`; the slicing engine (OrcaSlicer built for Android by `tools/slicer/stage_slicer.sh`), with `-Porcahandy.slicerDir=<folder>`.

Tests: `./gradlew :core:testAndroidHostTest :app:testDebugUnitTest`.

## Star history

<a href="https://www.star-history.com/?repos=itzskyeyt%2Forcahandy&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=itzskyeyt/orcahandy&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=itzskyeyt/orcahandy&type=date&legend=top-left" />
   <img alt="Star history" src="https://api.star-history.com/chart?repos=itzskyeyt/orcahandy&type=date&legend=top-left" width="600" />
 </picture>
</a>

## Contributors

<p align="center">Everyone who helped build OrcaHandy. I'm always happy to get pull requests, and everyone who helps gets a line here. Thank you!</p>

<div align="center">

| | Who | What they did |
| :---: | --- | --- |
| <img src="https://github.com/ItzSkyeYT.png?size=96" width="48" height="48" alt=""> | [Skye](https://github.com/ItzSkyeYT) | Made OrcaHandy |

</div>

<p align="center"><b>Want to help?</b> <a href=".github/CONTRIBUTING.md">CONTRIBUTING.md</a> says how to build it and what to keep in mind.</p>

## Special thanks

- [OrcaSlicer](https://github.com/OrcaSlicer/OrcaSlicer): I load Bambu's plugin and show Bambu's sign-in page the way it does.
- [open-bamboo-networking](https://github.com/ClusterM/open-bamboo-networking): its research notes taught me the plugin's interface and the printers' protocols (facts only, no code copied).
- [QEMU](https://www.qemu.org/) and [Termux](https://github.com/termux/termux-packages): their Android patches made the emulator build possible.
- [Material Icons](https://fonts.google.com/icons) (Apache License 2.0).

## Licence

OrcaHandy is free software under the [GNU General Public License v3.0](LICENSE), with one extra term from section 7(b): **forks must keep a visible thank-you to OrcaHandy and Skye** in their README (a line like "Based on OrcaHandy by Skye" with a link is enough). The exact wording is in [`NOTICE.md`](NOTICE.md). Forks are fine; pull requests are even better.
