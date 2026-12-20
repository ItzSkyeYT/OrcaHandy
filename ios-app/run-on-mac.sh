# Builds OrcaHandy for iOS on a macOS VM and starts it in the booted simulator: Android's own screens, drawn by
# Compose on the CPU there (the VM has no Metal). Test launch arguments add tools/fake_printer.py on the host's
# 127.0.0.1 (10.0.2.2 from the Mac) through the setup probe, use its camera on 8322, and send the self-test and screen
# to the host's inbox on 8766. Put the code in ~/orcahandy first (a tarball from 127.0.0.1:8765), then:
# curl -s 10.0.2.2:8765/app.sh | zsh. 12 Dec 2026.
clear
cd ~/orcahandy || exit 1
export JAVA_HOME=$HOME/tools/jdk-21.0.13.1+2/Contents/Home
rm -rf ios-app/src ios-app/build/androidUi
curl -fsS http://10.0.2.2:8765/orcahandy-ios.tgz | tar xz || { echo "fetch failed"; exit 1; }
echo "building... $(date +%H:%M:%S)"
rm -rf ios-app/build/bin
./gradlew -p ios-app linkDebugExecutableIosX64 > /tmp/a.log 2>&1
RC=$?
echo "gradle exit $RC $(date +%H:%M:%S)"
grep -E "^e: |BUILD" /tmp/a.log | cut -c1-178 | head -30
grep -A6 "What went wrong" /tmp/a.log | cut -c1-178 | head -8
curl -s -T /tmp/a.log http://10.0.2.2:8766/build.log >/dev/null 2>&1
[ $RC -eq 0 ] || exit 1
KEXE=$(ls ios-app/build/bin/iosX64/debugExecutable/*.kexe 2>/dev/null | head -1)
[ -n "$KEXE" ] || exit 1
APP=/tmp/OrcaHandy.app; rm -rf $APP; mkdir -p $APP
cp "$KEXE" $APP/OrcaHandy && cp ios-app/Info.plist $APP/Info.plist
codesign --force --sign - $APP 2>&1 | tail -1
DEV=$(xcrun simctl list devices booted | grep -oE '[0-9A-F-]{36}' | head -1)
echo "device $DEV"
xcrun simctl terminate $DEV dev.skye.orcahandy 2>/dev/null
xcrun simctl install $DEV $APP && echo installed
xcrun simctl launch $DEV dev.skye.orcahandy -addPrinterHost 10.0.2.2 -addPrinterSerial 22E00FAKE000001 -addPrinterCode testcod1 -addPrinterName "Fake P2S" -cameraPort 8322 -reportTo http://10.0.2.2:8766
