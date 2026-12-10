#!/bin/bash
# Runs every niche pack in sequence; progress in ~/packtest/status.txt
cd ~/packtest
for spec in "niche-forge-1.20.1 matchpatch-forge-1.20.1-0.1.0.jar" "niche-neoforge-1.21.1 matchpatch-neoforge-1.21.1-0.1.0.jar" "niche-fabric-1.21.1 matchpatch-fabric-1.21.1-0.1.0.jar" "niche-fabric-1.20.1 matchpatch-fabric-1.20.1-0.1.0.jar"; do
  set -- $spec
  echo "$(date +%T) start $1" >> status.txt
  HEAP=5G; [ $1 = niche-forge-1.20.1 ] && HEAP=6500M
  tools/run_pack.sh packs/$1 $2 out/$1 ${HEAP:-5G} > out/$1.runlog 2>&1
  if [ -f out/$1/selftest/report.json ]; then python3 tools/analyze.py out/$1 >> status.txt 2>&1; echo "$(date +%T) done $1" >> status.txt
  else echo "$(date +%T) FAILED $1 (no report)" >> status.txt; fi
done
echo "$(date +%T) ALL DONE" >> status.txt
