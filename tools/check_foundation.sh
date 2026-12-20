#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

required=(
  README.md
  AGENTS.md
  native/plugin-host/CMakeLists.txt
  native/plugin-host/src/main.cpp
  native/plugin-host/tests/fake_plugin.cpp
  tools/plugin_host.py
  tools/test_plugin_host.sh
  tools/android/build_qemu_user.sh
  tools/android/make_dev_sysroot.sh
  tools/android/device_run_qemu.sh
  tools/android/sockwatch.sh
  tools/android/patches/README.md
  tools/android/stage_emulator.sh
  native/plugin-host/src/nss_orcahost.c
  native/plugin-host/src/orca_host_resolve.h
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/guest/PluginHostFrames.kt
  core/src/androidHostTest/kotlin/dev/skye/orcahandy/core/guest/GuestProtocolTest.kt
  app/src/main/java/dev/skye/orcahandy/app/guest/G3Runner.kt
  app/src/main/java/dev/skye/orcahandy/app/guest/G4Activity.kt
  app/src/main/java/dev/skye/orcahandy/app/guest/LoopbackServer.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/guest/SignIn.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/PrinterGateway.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/GatewayModels.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/FakePrinterGateway.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/StatusFreshness.kt
  native/include/orca_mobile_gateway.h
  native/CMakeLists.txt
  native/src/orca_mobile_gateway_stub.c
  native/tests/header_smoke.c
  tools/validate_gateway_protocol.py
  tools/gateway_protocol.py
  tools/test_adapter_harness.py
  tools/test_adapter_harness.sh
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/StrictJsonParser.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/GatewayEnvelopeDecoder.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/GatewayRequestEncoder.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/BridgeTransport.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/BridgePrinterGateway.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/CommandPolicy.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/SimulatedPrinterAdapter.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/PrintMilestones.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/CompositePrinterGateway.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/lan/MqttConnection.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/lan/PrinterTls.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/lan/BambuReport.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/lan/BambuLanTransport.kt
  core/src/commonMain/kotlin/dev/skye/orcahandy/core/lan/LanPrinterConfig.kt
  core/src/androidMain/kotlin/dev/skye/orcahandy/core/lan/LanPrinterProbe.kt
  app/src/main/java/dev/skye/orcahandy/app/PrinterVault.kt
  app/src/main/java/dev/skye/orcahandy/app/ui/PrinterSetupScreen.kt
  tools/fake_printer.py
  tools/icon/orca_mark.py
  app/src/main/java/dev/skye/orcahandy/app/PrintWatchService.kt
  app/src/main/java/dev/skye/orcahandy/app/OrcaHandyApplication.kt
  app/src/main/java/dev/skye/orcahandy/app/PrintersViewModel.kt
  app/src/main/java/dev/skye/orcahandy/app/PrintNotifier.kt
  app/src/main/java/dev/skye/orcahandy/app/ui/Adaptive.kt
  tools/test_app.sh
  tools/smoke_emulator.py
  core/src/androidHostTest/resources/protocol/gateway-v1-envelopes.json
  core/src/commonTest/kotlin/dev/skye/orcahandy/core/PrinterRepositoryTest.kt
  core/src/androidHostTest/kotlin/dev/skye/orcahandy/core/GatewayEnvelopeDecoderTest.kt
  core/src/commonTest/kotlin/dev/skye/orcahandy/core/GatewayRequestEncoderTest.kt
  core/src/commonTest/kotlin/dev/skye/orcahandy/core/BridgePrinterGatewayTest.kt
  tools/test_core.sh
  tools/test_native.sh
)


for path in "${required[@]}"; do
  test -f "$ROOT/$path" || { echo "missing: $path" >&2; exit 1; }
done

grep -q 'interface PrinterGateway' "$ROOT/core/src/commonMain/kotlin/dev/skye/orcahandy/core/PrinterGateway.kt"
grep -q 'sealed interface GatewayEvent' "$ROOT/core/src/commonMain/kotlin/dev/skye/orcahandy/core/GatewayModels.kt"
grep -q 'class FakePrinterGateway' "$ROOT/core/src/commonMain/kotlin/dev/skye/orcahandy/core/FakePrinterGateway.kt"
grep -q 'ORCA_MOBILE_GATEWAY_API_VERSION 1' "$ROOT/native/include/orca_mobile_gateway.h"

if grep -rqE '"(raw_command|raw_gcode|mqtt_topic|payload_passthrough)"' \
  "$ROOT/core/src/commonMain/kotlin/dev/skye/orcahandy/core/GatewayRequestEncoder.kt"; then
  echo 'request encoder must not emit passthrough fields' >&2
  exit 1
fi

"$ROOT/tools/test_adapter_harness.sh"

if command -v cc >/dev/null 2>&1; then
  cc -std=c11 -Wall -Wextra -Werror -fsyntax-only \
    -I"$ROOT/native/include" \
    "$ROOT/native/tests/header_smoke.c"
fi

if find "$ROOT" -type f \( -name '*.pem' -o -name '*.key' -o -name '*.p12' -o -name '*.jks' \) -print -quit | grep -q .; then
  echo 'possible credential file found in repository' >&2
  exit 1
fi

echo 'foundation structure: OK'
