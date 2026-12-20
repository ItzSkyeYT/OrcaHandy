# Builds OrcaHandy for real iPhones on a macOS VM and packs it as an .ipa for sideloading: SideStore, AltStore or
# Sideloadly sign it with the iPhone owner's free Apple ID. Only an
# ad-hoc signature here. Fetched from the share as 10.0.2.2:8765/ipa.sh with the code as orcahandy-ios.tgz, then:
# curl -s 10.0.2.2:8765/ipa.sh | zsh. The .ipa and the build's log go back to the host's inbox on 8766.
clear
# KIND=debug links faster and isn't optimised: the release link met two copies of androidx.lifecycle's ViewModelProvider
# (the simulator's debug builds link).
KIND=${KIND:-release}
CAP=${(C)KIND}
cd ~/orcahandy || exit 1
export JAVA_HOME=$HOME/tools/jdk-21.0.13.1+2/Contents/Home
rm -rf ios-app/src ios-app/build/androidUi
curl -fsS http://10.0.2.2:8765/orcahandy-ios.tgz | tar xz || { echo "fetch failed"; exit 1; }
echo "building for iPhones ($KIND)... $(date +%H:%M:%S)"
rm -rf ios-app/build/bin/iosArm64
# A release link of the whole app wants more than the 3 GB the simulator's debug builds get.
./gradlew -p ios-app -Dorg.gradle.jvmargs=-Xmx6g link${CAP}ExecutableIosArm64 > /tmp/ipa.log 2>&1
RC=$?
echo "gradle exit $RC $(date +%H:%M:%S)"
grep -E "^e: |BUILD" /tmp/ipa.log | cut -c1-178 | head -20
grep -A6 "What went wrong" /tmp/ipa.log | cut -c1-178 | head -8
curl -s -T /tmp/ipa.log http://10.0.2.2:8766/ipa-build.log >/dev/null 2>&1
[ $RC -eq 0 ] || exit 1
KEXE=$(ls ios-app/build/bin/iosArm64/${KIND}Executable/*.kexe 2>/dev/null | head -1)
[ -n "$KEXE" ] || { echo "no executable"; exit 1; }
W=/tmp/ipa; rm -rf $W; mkdir -p $W/Payload/OrcaHandy.app
cp "$KEXE" $W/Payload/OrcaHandy.app/OrcaHandy && cp ios-app/Info-iPhone.plist $W/Payload/OrcaHandy.app/Info.plist
plutil -lint $W/Payload/OrcaHandy.app/Info.plist
codesign --force --sign - $W/Payload/OrcaHandy.app 2>&1 | tail -1
lipo -info $W/Payload/OrcaHandy.app/OrcaHandy
(cd $W && zip -qry OrcaHandy.ipa Payload)
ls -la $W/OrcaHandy.ipa
curl -s -T $W/OrcaHandy.ipa http://10.0.2.2:8766/OrcaHandy.ipa >/dev/null && echo "IPA SENT $(date +%H:%M:%S)"
