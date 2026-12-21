# Contributing to OrcaHandy

Thank you for wanting to help! OrcaHandy is a personal project: I'm Skye, and I make it in my spare time with a P2S on the desk. Pull requests are very welcome, from a typo fix to a whole feature, and everyone who contributes gets a row in the README's [contributors table](https://github.com/ItzSkyeYT/OrcaHandy#contributors) saying what they did.

Being a hobby project, reviews can take a while. That's never a sign your work isn't wanted.

- **Questions** go to [Discussions](https://github.com/ItzSkyeYT/OrcaHandy/discussions/categories/q-a).
- **Bugs and ideas** go in an [issue](https://github.com/ItzSkyeYT/OrcaHandy/issues/new/choose), using the forms.
- **Something big?** Open an issue or a discussion first, so we agree on the shape before you spend a weekend on it. The [roadmap](https://github.com/ItzSkyeYT/OrcaHandy#roadmap) says what's already planned.
- **Security problems** go through the [security policy](SECURITY.md), never a public issue.

Everyone here follows the [code of conduct](CODE_OF_CONDUCT.md).

## Building

You need JDK 17 or newer and the Android SDK with platform 37 (the app compiles against 37.2, the `core` module against 37.0; Android Studio's SDK Manager has both). Then:

```bash
git clone https://github.com/ItzSkyeYT/OrcaHandy.git
cd OrcaHandy
./gradlew :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Android Studio opens the folder as it is and builds the same way. The app runs on Android 9 and newer.

A debug build installs as `dev.skye.orcahandy`, the same app as a release, so it replaces it. To keep your everyday OrcaHandy and its printers untouched, give the test build its own package:

```bash
./gradlew :app:assembleDebug -Porcahandy.applicationIdSuffix=.dev
```

It installs next to the real one as "OrcaHandy (dev test)".

### Bambu Cloud is optional

That build has everything except Bambu Cloud: local-network printers and the demo printers work, signing in to a Bambu account doesn't. For most changes that's all you need.

Bambu Cloud runs Bambu's own network plugin, unmodified, under an x86-64 emulator (QEMU) inside the app. The emulator and its guest files are build outputs kept outside the repository, and building them needs x86-64 Linux and the Android NDK:

1. `tools/android/build_qemu_user.sh <work folder>` builds `qemu-x86_64` for arm64 Android (it also needs meson, ninja, pkg-config, curl and patch).
2. `tools/test_plugin_host.sh` builds `native/plugin-host` and checks it.
3. `tools/android/make_dev_sysroot.sh` puts together a development x86-64 sysroot from your own system. A release uses `tools/android/make_guest.sh` instead: Ubuntu 24.04's packages, with `plugin-host` built against them (it needs podman or docker).
4. `tools/android/stage_emulator.sh` stages all of it into one empty folder.
5. `./gradlew :app:assembleDebug -Porcahandy.emulatorDir=<that folder>`

Each script prints what it needs when you run it without arguments. The plugin itself never comes from the build: the app downloads it from Bambu at first sign-in. Bambu Cloud works on arm64 phones only.

## Running the tests

```bash
./gradlew :core:testDebugUnitTest :app:testDebugUnitTest
```

Most of the logic lives in `core` and is tested there without a phone, a printer or the internet: fake MQTT brokers, a fake RTSPS camera, and protocol fixtures shared with the Python tools.

If you touch `native/plugin-host` or `tools/plugin_host.py` (x86-64 Linux, CMake, a C++ compiler and Python 3):

```bash
tools/test_plugin_host.sh
```

It builds plugin-host and runs `python3 tools/plugin_host.py selftest` against a fake plugin: no network, no Bambu binary, no account. With `qemu-x86_64` installed it runs the selftest again under the emulator. `tools/test_adapter_harness.sh` checks the gateway protocol fixtures with Python alone.

**No Bambu printer?** The demo printers in the app need nothing at all, and `tools/fake_printer.py` is a pretend P2S on your network that the app can add like a real one (from the Android emulator, your PC is `10.0.2.2`). Its file header lists the options.

## Project layout

| Folder | What's in it |
|---|---|
| `app/` | The Android app: Jetpack Compose screens (Material 3 Expressive), the encrypted printer vault, notifications, Bambu sign-in, and the process that runs the emulator |
| `core/` | An Android library with no UI: the `PrinterGateway` contract, the local-network client (MQTT over TLS, camera), the protocol encoder and strict decoder, the demo printers. Most tests live here |
| `native/` | C and C++. `native/plugin-host/` is the small x86-64 program that loads Bambu's plugin inside the emulator and talks to the app in framed JSON |
| `tools/` | Test runners, the fake printer, `plugin_host.py`, the emulator build and staging scripts (`tools/android/`), and the generator for the app's mark (`tools/icon/`) |

## The rules that don't bend

These protect the people who use the app, and they're also in `AGENTS.md` for AI coding agents. A pull request that breaks one gets closed, however good the rest of it is.

1. **No real printer or account details, ever.** Never put a real IP address, serial number, access code, token or certificate in code, tests, docs, logs, screenshots or issues. Use made-up values, as the tests and the fake printer do. Configs redact their secrets in `toString()`; keep it that way.
2. **Typed, bounded printer actions only.** Everything the app can send to a printer is a typed request with checked limits (pause, stop, a heater target within range, and so on). No raw G-code box, no MQTT or HTTP passthrough, not even a hidden one. That's what makes confirmations, capability checks and tests possible.
3. **Hands off Bambu's plugin.** It comes from Bambu, onto the user's phone, and runs as it is. Never modify it, patch it or preload anything into it, never commit or bundle it, and never read its memory or keys. If a feature needs any of that, the feature doesn't get built.
4. **Honest identity.** Requests OrcaHandy makes itself never claim to be Bambu Studio.

## Pull requests

- One change per pull request. Two fixes are two pull requests.
- Build it, run the tests, and try it on a phone. Demo printers or the fake printer count if you don't have a Bambu printer; say in the pull request what you tested on.
- For UI changes, add screenshots or a short recording, in light and dark, and in landscape if the screen has a landscape layout (`app/.../ui/Adaptive.kt` has the breakpoints).
- Match the code around you: Kotlin, Jetpack Compose, Material 3 Expressive components. The app's voice is playful, but never at the cost of a fact or a warning.
- If you change the gateway contract, write the tests first.
- Update the docs your change makes wrong, and say in the pull request why, for a decision someone will later wonder about.
- Rebase onto `main` rather than merging it in. I may squash or rebase on merge.

## Commits

- A short subject that says what changed, in the imperative: "Add fan speed controls", "Fix the finish time after midnight". A body that says why, when it isn't obvious.
- One topic per commit where you can.
- Other projects' research is welcome as a source of facts. Code from elsewhere comes in only when its licence allows it, with its author kept and the source named in the commit.

## Using AI tools

AI tools are welcome. You're still the author of what you send, so:

- Say in the pull request which tool helped, and with what.
- Read every line before you send it. Take out what the change doesn't need, and check that the code is right, not only that it compiles.
- Run it, as with any pull request. One that was never run will be closed.
- The same for issues: describe what you saw yourself.

## Translations

OrcaHandy is in English for now, and its text is being moved into Android string resources so it can be translated. Translations arrive as pull requests that edit those strings:

- A language is one file, `app/src/main/res/values-<language>/strings.xml`, copied from `app/src/main/res/values/strings.xml`. For example `values-fr` for French, or `values-pt-rBR` for Portuguese (Brazil).
- Keep placeholders such as `%1$s` and `%d` exactly as they are, and keep the string names.
- Leave out any string you're unsure of: the app falls back to English for it.
- Spotted a wrong translation but don't want to open a pull request? The [translation form](https://github.com/ItzSkyeYT/OrcaHandy/issues/new?template=translation_report.yml) takes one line.

Translators get a row in the contributors table like everyone else.

## Credit

Everyone who contributes is in the README's contributors table, with a line on what they did: code, translations, testing on a printer model I don't have, design, or a bug report that cracked something. The pull request template asks how you'd like to be credited; "no credit, thanks" is fine too.

## Licence

OrcaHandy is free software under the [GNU General Public License v3.0](../LICENSE), with one extra term under section 7(b). In plain words: if you publish a modified version, such as a fork, keep a visible thank-you to OrcaHandy and Skye, with a link to this repository, in its README and in any About or credits screen it has. A line like "Based on OrcaHandy by Skye" is enough. The exact wording is in [`NOTICE.md`](../NOTICE.md).

Forks are fine, that's what the GPL is for. A pull request is even better: everyone gets your work, and you get your row in the table.

By sending a pull request, you agree that your contribution is released under the same licence and term.

OrcaHandy isn't affiliated with or endorsed by Bambu Lab.
