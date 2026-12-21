#!/usr/bin/env bash
# Cloud camera tests on a test phone (its adb serial in $ANDROID_SERIAL), through the debug build's receiver.
# On that phone the printer is NOT added by IP, so its camera always goes through Bambu Cloud; an account is signed in.
#
# Rules there: hold the phone's lock (PHONE_LOCK below) for every adb call, never `logcat -c`,
# touch only dev.skye.orcahandy (other apps on the phone keep their data). The phone is PIN-locked:
# these tests never need its screen. Each camera ask spends one of Bambu's handouts, so space them out
# (refusals come in runs; a lone ask after a quiet spell usually gets through).
#
# usage: cloud_camera_tests.sh MODE [ARG]
#   check            the camera's address only (no camera; counts like an ask)
#   probe            a fresh plugin, then one check
#   view             a 20 s view (it lingers 90 s after)
#   return           a view, then the camera again 30 s after it closed (should join, no ask)
#   bgfreeze [S]     a view, Settings in front S s (Android freezes the app), back, the camera again
#   linkfreeze [S]   Settings in front S s, back, then the camera's own wait for the printer's report (no ask)
#   restart          a fresh plugin, waiting until it is signed in
set -u
adb=${ADB:-$HOME/Android/Sdk/platform-tools/adb}
p=${ANDROID_SERIAL:?set ANDROID_SERIAL to the adb serial of the test phone}
R=dev.skye.orcahandy/dev.skye.orcahandy.app.DebugMediaReceiver
# A lock other users of the same phone share (a file path); any file works when nobody else uses it.
lock=${PHONE_LOCK:-${TMPDIR:-/tmp}/orcahandy-phone.lock}

say() { echo "== $(date +%T) $*"; }
send() { flock -w 60 "$lock" "$adb" -s $p shell am broadcast -n $R --es mode "$@" >/dev/null; }
lines() { flock -w 60 "$lock" timeout 20 "$adb" -s $p logcat -d -v time -s OrcaCloud:V OrcaMediaTest:V |
  awk -v s="$1" '$2>=s' | grep -E "$2" | grep -v -E 'printer message|opt-in' | cut -c7-170; }
signed_in() {
  for _ in $(seq 1 40); do local s; s=$(date +%T); send status; sleep 2
    lines "$s" 'account: SIGNED_IN' | grep -q . && return 0; done; return 1; }
check() { local s; s=$(date +%T); send check; out=""
  for _ in $(seq 1 25); do sleep 1; out=$(lines "$s" 'check:'); [ -n "$out" ] && break; done
  say "check -> ${out##*check: }"; }
again() { local s; s=$(date +%T); send cloud --es protocol tutk; sleep 24
  lines "$s" 'camera:|camera_start|first sample|stopped' | sed 's/^\([0-9:.]*\) [^:]*: /\1 /'; }
front() { flock -w 60 "$lock" "$adb" -s $p shell "$@" >/dev/null 2>&1; }

case "${1:-}" in
  check) check ;;
  probe) send restartplugin; sleep 3; signed_in; check ;;
  view) again ;;
  restart) send restartplugin; sleep 3; signed_in && say "signed in again" ;;
  return) say "view"; again; sleep 30; say "back after 30 s"; again ;;
  bgfreeze)
    say "view"; again
    front am start -a android.settings.SETTINGS; say "Settings in front"; sleep "${2:-200}"
    front monkey -p dev.skye.orcahandy -c android.intent.category.LAUNCHER 1; say "OrcaHandy back in front"
    sleep 1; again ;;
  linkfreeze)
    front am start -a android.settings.SETTINGS; say "Settings in front"; sleep "${2:-200}"
    front monkey -p dev.skye.orcahandy -c android.intent.category.LAUNCHER 1; say "OrcaHandy back in front"
    s=$(date +%T); send report --ez camera true; sleep 45
    lines "$s" 'report:|Bambu Cloud connection|camera:' ;;
  *) sed -n '2,/^set -u/p' "$0" | sed '$d'; exit 2 ;;
esac
