#!/bin/bash
# Runs every niche pack in sequence; progress in ~/packtest/status.txt
cd ~/packtest
mkdir -p out
failed=0
for spec in "niche-forge-1.20.1 matchpatch-forge-1.20.1-0.1.0.jar" "niche-neoforge-1.21.1 matchpatch-neoforge-1.21.1-0.1.0.jar" "niche-fabric-1.21.1 matchpatch-fabric-1.21.1-0.1.0.jar" "niche-fabric-1.20.1 matchpatch-fabric-1.20.1-0.1.0.jar"; do
  set -- $spec
  echo "$(date +%T) start $1" >> status.txt
  HEAP=5G; [ $1 = niche-forge-1.20.1 ] && HEAP=6500M
  if tools/run_pack.sh "packs/$1" "$2" "out/$1" "$HEAP" > "out/$1.runlog" 2>&1; then
    echo "$(date +%T) passed $1" >> status.txt
  else
    echo "$(date +%T) FAILED $1" >> status.txt
    failed=1
  fi
  attempt=$(cat "out/$1/latest-attempt.txt" 2>/dev/null)
  if [ -n "$attempt" ] && [ -f "$attempt/selftest/report.json" ]; then
    python3 tools/analyze.py "$attempt" >> status.txt 2>&1
  fi
done
echo "$(date +%T) ALL DONE" >> status.txt
exit "$failed"
