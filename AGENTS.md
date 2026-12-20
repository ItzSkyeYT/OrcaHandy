# For coding agents

- Start from the README. The code is the documentation: `core` (pure Kotlin: the printer protocol, models and
  estimates, with tests), `app` (the Android app), `cam` and `cam-core` (OrcaHandy Cam, the spare-phone camera).
- Signed actions go through Bambu's official, unmodified network plugin, under an x86-64 emulator in a child process;
  read-only status is native. Never modify, patch, preload into, bundle or commit the plugin.
- The app reaches printers through one small adapter boundary (`PrinterGateway`, `GatewayModels` in `core`), never
  through MQTT or REST calls spread through UI code.
- Never put credentials, private keys, tokens, printer access codes, serial numbers or home addresses in code, tests,
  commits or messages.
- Tests: `./gradlew :core:testAndroidHostTest :app:testDebugUnitTest`.
- Publish, push or open pull requests only when the owner asks.
