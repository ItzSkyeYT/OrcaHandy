# Relaunches OrcaHandy in the booted simulator with the test arguments, then sends its log, the system's view of it and a
# screenshot to the host's inbox.
DEV=$(xcrun simctl list devices booted | grep -oE '[0-9A-F-]{36}' | head -1)
xcrun simctl terminate $DEV dev.skye.orcahandy 2>/dev/null
xcrun simctl launch $DEV dev.skye.orcahandy -addPrinterHost 10.0.2.2 -addPrinterSerial 22E00FAKE000001 -addPrinterCode testcod1 -addPrinterName "Fake P2S" -cameraPort 8322 -reportTo http://10.0.2.2:8766
sleep ${1:-30}
xcrun simctl spawn $DEV log show --last 2m --style compact --predicate 'process == "OrcaHandy" OR eventMessage CONTAINS[c] "orcahandy"' > /tmp/app.log 2>&1
xcrun simctl spawn $DEV launchctl list 2>/dev/null | grep -i orcahandy >> /tmp/app.log
curl -s -T /tmp/app.log http://10.0.2.2:8766/app.log >/dev/null
xcrun simctl io $DEV screenshot /tmp/sim.png >/dev/null 2>&1 && curl -s -T /tmp/sim.png http://10.0.2.2:8766/sim.png >/dev/null
echo "relaunch report sent $(date +%H:%M:%S)"
