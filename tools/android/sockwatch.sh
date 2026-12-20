#!/system/bin/sh
# Device-side socket watcher for tools/plugin_host.py (gate G2).
# usage: sh sockwatch.sh PID
#
# Prints "tcp <local-hex> <peer-hex>" for every TCP socket held by PID or its
# descendants, "pid <n>" for descendants and "rss <kB>" (peak resident memory
# of PID), until PID exits. It only reads /proc and `ps`; it never attaches to
# the process.

P=$1
[ -n "$P" ] || exit 64
n=0
KIDS=""
while [ -d "/proc/$P" ]; do
  if [ $((n % 10)) -eq 0 ]; then
    KIDS=$(ps -A -o PID=,PPID= 2>/dev/null | awk -v p="$P" '
      { pp[$1] = $2 }
      END {
        t[p] = 1; changed = 1
        while (changed) { changed = 0; for (k in pp) if (!(k in t) && (pp[k] in t)) { t[k] = 1; changed = 1 } }
        for (k in t) if (k != p) printf "%s ", k
      }')
    for k in $KIDS; do echo "pid $k"; done
    sed -n 's/^VmHWM:[^0-9]*\([0-9]*\).*/rss \1/p' "/proc/$P/status" 2>/dev/null
  fi
  n=$((n + 1))
  INO=""
  for q in $P $KIDS; do
    INO="$INO$(ls -l /proc/$q/fd 2>/dev/null | sed -n 's/.*socket:\[\([0-9]*\)\].*/\1/p' | tr '\n' '|')"
  done
  if [ -n "$INO" ]; then
    cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | awk -v ino="|$INO" \
      'index(ino, "|" $10 "|") && $3 !~ /^0+:0000$/ { print "tcp", $2, $3 }'
  fi
  sleep 0.02
done
