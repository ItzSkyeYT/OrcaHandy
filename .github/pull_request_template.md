<!--
Thank you! A small pull request that does one thing, and has been run on a phone, is the easiest
to merge. CONTRIBUTING.md has the details. For something big, ask first in Discussions so nobody's
weekend goes to waste: https://github.com/ItzSkyeYT/OrcaHandy/discussions

Delete any section below that doesn't apply rather than leaving it empty.
-->

## What and why

<!-- What a user would notice, and what problem it solves. If an AI tool helped, say which one
and with what. -->

<!-- One "Fixes #123" per line so GitHub closes each issue on merge. Delete the line if none applies. -->
Fixes #

## How it was tested

- Unit tests: <!-- ./gradlew :core:testDebugUnitTest :app:testDebugUnitTest, plus tools/test_plugin_host.sh if you touched native/plugin-host or tools/plugin_host.py -->
- Phone and Android version: <!-- or "Android emulator", or "not run on a device" and why -->
- Printer: <!-- model, and how it was reached: local network, Bambu Cloud, a demo printer or tools/fake_printer.py -->
- What you did to convince yourself it works:

## Screenshots

<!-- UI changes only; delete this section otherwise. Light and dark, plus landscape if the screen
has a landscape layout. For animations and gestures, a short recording beats a still. Hide serial
numbers, IP addresses, account names and any printer names you'd rather keep private. -->

| Before | After |
| --- | --- |
|  |  |

## Checklist

<!-- If a box doesn't fit, leave it unticked and say why: an explained exception is fine, a silent
one isn't. -->

- [ ] No real access codes, serial numbers, IP addresses, tokens or certificates in the code, tests, logs or screenshots
- [ ] Tests pass, and new behaviour has tests where it can
- [ ] No raw command surface: printer actions stay typed and bounded (no G-code, MQTT or HTTP passthrough)
- [ ] Bambu's plugin is untouched: not modified, patched, preloaded into, read from, bundled or committed
- [ ] Docs updated where this change makes them wrong (README, comments)
- [ ] No drive-by refactors riding along

## How should the README credit you?

<!-- Everyone who contributes gets a row in the README's contributors table. Give the name or handle
to show (your GitHub handle is fine) and a short line on what you did, like "Fan speed controls" or
"French translation". Write "no credit, thanks" if you'd rather not be listed. -->

- Name or handle:
- What you did:

---

Commits may be squashed or rebased on merge. Say so here if you'd rather do that yourself.
