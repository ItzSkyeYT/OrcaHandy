#!/usr/bin/env python3
"""
What the AMS's percentage does against OrcaHandy's own gram count during prints (logging added 18 Dec). Reads the
phone's log lines on stdin, e.g.:

    adb shell 'grep -h "OrcaSpools: spool" /sdcard/Android/data/dev.skye.orcahandy/files/logs/orcahandy*.log' \
        | python3 tools/spool_ticks.py

For each tick while printing (the AMS going from a to b %), the count at that moment in percent of the roll. If the AMS
floors, the count sits just above b (b to b+1); if it rounds, around b+0.5 +/- 0.5; a count well below b means the AMS is
late (lag) or the count runs ahead. Says which it looks like, per spool and overall.
"""
import re
import statistics
import sys

TICK = re.compile(
    r"^(?P<date>\d{4}-\d\d-\d\d) (?P<time>\d\d:\d\d:\d\d)\S* .*OrcaSpools: spool (?P<slot>.+?): AMS (?P<a>\?|\d+) \u2192 (?P<b>\d+) % "
    r"(?P<phase>while printing|\d+ min after a print|between prints) \(count (?P<count>[\d.]+) g, (?P<cpct>[\d.]+) % of (?P<net>\d+) g\)"
)


def main() -> None:
    ticks = []
    for line in sys.stdin:
        m = TICK.search(line)
        if m:
            ticks.append(m.groupdict())
    printing = [t for t in ticks if t["phase"] == "while printing" and t["a"] != "?" and int(t["b"]) < int(t["a"])]
    print(f"{len(ticks)} AMS ticks read, {len(printing)} downward while printing")
    if not printing:
        return
    by_slot = {}
    for t in printing:
        by_slot.setdefault(t["slot"], []).append(t)
    offsets = []
    for slot, items in by_slot.items():
        print(f"\n{slot}:")
        for t in items:
            off = float(t["cpct"]) - int(t["b"])
            offsets.append(off)
            print(f"  {t['time']}  AMS {t['a']} -> {t['b']} %  count {t['cpct']} %  (count - AMS: {off:+.2f})")
    med = statistics.median(offsets)
    spread = (max(offsets) - min(offsets)) if len(offsets) > 1 else 0.0
    print(f"\ncount - AMS at the tick: median {med:+.2f} points, spread {spread:.2f} ({len(offsets)} ticks)")
    if 0.0 <= med <= 1.0 and spread <= 1.2:
        print("looks like: the AMS floors, and ticks on time (the count is in the step just above it)")
    elif -0.5 <= med <= 0.5 and spread <= 1.2:
        print("looks like: the AMS rounds")
    elif med < 0:
        print(f"looks like: the AMS is late, or the count runs ahead: about {-med:.1f} points of the roll")
    else:
        print("looks like: the count lags the AMS (prints missed, or waste outside the G-code)")


if __name__ == "__main__":
    main()
