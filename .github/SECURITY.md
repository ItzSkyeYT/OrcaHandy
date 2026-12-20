# Security

OrcaHandy looks after things that matter: your printers' access codes, serial numbers and addresses, and the sign-in to your Bambu account. If you find a way for any of that to leak, or for someone else to control a printer, I'd like to hear about it before anyone else does.

## Which versions get fixes

Only the latest release. Please update first and check the problem is still there. The version is on **About & settings** (tap the account button at the top right of the printer list), in the line that says "Version 1.0" or later.

## Reporting a security problem

Please don't open a public issue, discussion or pull request for it. Go to the repository's **Security** tab and choose **Report a vulnerability** instead. Only the maintainer sees the report, and we can talk it through there in private.

Say what you found, the OrcaHandy version, your phone and Android version, the printer model if it matters, and the steps to make it happen. Leave out your own access codes, serial numbers, IP addresses and tokens: a made-up value shows the problem just as well.

If the button isn't there, open an issue that says only "I have a security report, how do I send it?", with no details, and I'll find a private way.

OrcaHandy is a personal project on a hobby schedule, so there's no timetable I can promise. I aim to answer within a week, and the fix goes into the next release, sooner if it's serious. Once it's out, I'm glad to thank you by name in the release notes, if you'd like that.

## What counts

Anything in OrcaHandy's own code that exposes someone's data, lets someone else act as them, or runs code it shouldn't. In particular:

- **The access-code vault.** Access codes are sealed with the Android Keystore and should never show up in logs, backups, exports, notifications or `toString()`.
- **Certificate pinning on the local network.** The printer's certificate must name its serial number and match the fingerprint pinned on the first connection. A way to make the app trust a different machine, or talk to a printer without TLS, counts.
- **The plugin download checks.** The app takes Bambu's plugin only over HTTPS from Bambu's own domains, only for the ABI line plugin-host is written for, only as an x86-64 shared object, and, for a build that was tested, only with the recorded SHA-256. The kept copy is hashed again before each start. A way to slip the app a different file counts.
- **Sign-in.** The loopback server that receives the ticket after Google or Apple sign-in in the browser, and the page bridge between Bambu's sign-in page and the app. Another app or another web page getting hold of the ticket, or reaching the bridge, counts.
- **The bridge to the emulated plugin.** Only typed, bounded requests should cross it. A way to push raw MQTT, G-code or other commands through it counts.
- **Anything else that could leak** tokens, access codes, serial numbers or IP addresses: logs, diagnostics, notifications, widgets, shared images.

## What doesn't

- **Bambu Lab's own software and servers:** the network plugin itself, Bambu's cloud, the printer firmware, Bambu Handy. Those belong to Bambu Lab, so please report them to Bambu Lab. If OrcaHandy makes a Bambu problem worse, that part is in scope.
- **How the printer's local mode works.** Anyone on your network who has the access code can talk to the printer, and in Developer Mode can control it. That is the firmware's design, not something OrcaHandy can change.
- **Attacks that need someone's unlocked phone in hand**, a rooted phone, or a debug build installed on purpose.

A bug that isn't about security goes in an [issue](https://github.com/ItzSkyeYT/OrcaHandy/issues/new/choose) as usual.
