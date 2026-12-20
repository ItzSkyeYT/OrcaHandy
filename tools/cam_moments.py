#!/usr/bin/env python3
"""
When the print head parks at each layer, against when OrcaHandy Cam's timelapse still comes (18 Dec; the Cam writes one
line per picture to files/timelapse-moments.log). Reads those lines on stdin, e.g.:

    ssh user@192.168.1.10 'adb shell run-as dev.skye.orcahandy.cam cat files/timelapse-moments.log' \
        | python3 tools/cam_moments.py

A line: "12-18 19:04:11 layer 12 camera awake, still at +420 ms, change ms:level 33:14 66:12 ...". "level" is how much the
picture changed since the one before (a 32 x 18 grid of brightness, 0 = nothing moved). The head parked shows as a run of
low levels; the printer's own timelapse on, there should be one at each layer. For each line: the quietest run, and
whether the still fell inside it.
"""
import re
import statistics
import sys

LINE = re.compile(r"^(?P<when>\S+ \S+) (?P<label>layer \S+) camera (?P<cam>awake|woke for it), still at (?P<still>\+\d+ ms|none in the window), change ms:level (?P<steps>.*)$")
QUIET = 2  # a level at or under this: nothing much moved


def quiet_runs(steps):
    runs, start, last = [], None, None
    for ms, level in steps:
        if level <= QUIET:
            if start is None:
                start = ms
            last = ms
        elif start is not None:
            runs.append((start, last))
            start = None
    if start is not None:
        runs.append((start, last))
    return [r for r in runs if r[1] - r[0] >= 60]  # at least about two pictures


def main() -> None:
    rows = []
    for raw in sys.stdin:
        m = LINE.match(raw.strip())
        if not m:
            continue
        steps = []
        for pair in m["steps"].split():
            if pair.startswith("lens:"):
                steps.append((-1, 999))  # another lens: a quiet run never spans it
                continue
            if ":" in pair:
                ms, level = pair.split(":", 1)
                if ms.isdigit() and level.isdigit():
                    steps.append((int(ms), int(level)))
        still = int(m["still"][1:-3]) if m["still"].startswith("+") else None
        runs = quiet_runs(steps)
        inside = still is not None and any(a - 50 <= still <= b + 50 for a, b in runs)
        rows.append((m["when"], m["label"], m["cam"], still, runs, inside))
        shown = ", ".join(f"{a}-{b} ms" for a, b in runs) or "none"
        print(f"{m['when']}  {m['label']:<10} camera {m['cam']:<12} still {('+' + str(still) + ' ms') if still is not None else '-':>9}  quiet: {shown}  {'still in it' if inside else ''}")
    if not rows:
        print("no lines read")
        return
    with_quiet = [r for r in rows if r[4]]
    print(f"\n{len(rows)} pictures; {len(with_quiet)} with a quiet run (the head parked?); still inside one: {sum(1 for r in rows if r[5])}")
    if with_quiet:
        starts = [r[4][0][0] for r in with_quiet]
        print(f"the first quiet run starts at +{statistics.median(starts):.0f} ms (median)")
    woke = sum(1 for r in rows if r[2] == "woke for it")
    stills = [r[3] for r in rows if r[3] is not None]
    if stills:
        print(f"the still comes at +{statistics.median(stills):.0f} ms (median); the camera had to wake {woke} times of {len(rows)}")


if __name__ == "__main__":
    main()
