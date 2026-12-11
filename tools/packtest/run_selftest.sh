#!/usr/bin/env bash
# run_selftest.sh <server dir> <matchpatch jar> <out dir> [heap, default 5G]
# Starts the dedicated server with -Dmatchpatch.selftest, waits for it to stop itself, then collects
# report.json, the log, crash reports and recipe/tag load errors into <out dir>.
set -uo pipefail
server=$(realpath "$1"); jar=$(realpath "$2"); out=$(realpath -m "$3"); heap=${4:-5G}
mc=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["mc"])' "$server/packtest.json")
loader=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["loader"])' "$server/packtest.json")
case $mc in 1.20.1) jdk=$HOME/.local/jdks/jdk-17 ;; *) jdk=$HOME/.local/jdks/jdk-21 ;; esac
mkdir -p "$out" || exit 1
if [ -e "$out/exit.txt" ] || [ -e "$out/console.log" ] || [ -e "$out/selftest" ]; then
  echo "Choose a fresh output directory: $out" >&2
  exit 1
fi
rm -f "$server"/mods/matchpatch-*.jar || exit 1
cp "$jar" "$server/mods/" || exit 1
find "$server/mods" -maxdepth 1 -name '*.jar' -printf '%f\n' | sort > "$out/mods.txt" || exit 1
rm -rf "$server/crash-reports" "$server/logs/latest.log"
args="-Xmx$heap -Xms1G -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Dmatchpatch.selftest=$out/selftest"
cd "$server"
if [ "$loader" = fabric ]; then
  cmd=("$jdk/bin/java" $args -jar server.jar nogui)
else
  echo "$args" > user_jvm_args.txt
  cmd=(env PATH="$jdk/bin:$PATH" bash run.sh nogui)
fi
start=$(date +%s)
# A hard memory cap: the job is killed instead of pushing the machine into swap.
timeout 45m systemd-run --user --scope --quiet -p MemoryMax=8G -p MemorySwapMax=0 "${cmd[@]}" \
  < /dev/null > "$out/console.log" 2>&1 &
job=$!
# Watchdog: a crashed loader often leaves non-daemon threads alive; stop once the log is quiet for 6 min
# (the self-test logs every step, so a silent log means nothing is happening).
while kill -0 $job 2>/dev/null; do
  sleep 20
  if [ $(( $(date +%s) - $(stat -c %Y "$out/console.log") )) -gt 360 ]; then
    echo "watchdog: log quiet for 6 min, stopping" >> "$out/console.log"
    pkill -TERM -P $job; sleep 10; pkill -KILL -P $job
  fi
done
wait $job; code=$?
echo "exit $code after $(( $(date +%s) - start )) s" > "$out/exit.txt"
cp logs/latest.log "$out/" 2>/dev/null
cp -r crash-reports "$out/" 2>/dev/null
grep -E 'Parsing error loading recipe|Couldn.t load tag|Couldn.t parse data file|Failed to load (recipe|tag)|Unknown (item|tag)' \
  logs/latest.log > "$out/load-errors.txt" 2>/dev/null
grep -iE 'matchpatch|match & patch' logs/latest.log | grep -iE 'error|exception|warn' > "$out/matchpatch-errors.txt" 2>/dev/null
cat "$out/exit.txt"
exit "$code"
