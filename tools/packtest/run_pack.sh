#!/usr/bin/env bash
# run_pack.sh <server dir> <jar> <out dir> [heap]: run_selftest.sh, pruning mods with missing deps between tries.
here=$(dirname "$(realpath "$0")")
for try in $(seq 1 15); do
  "$here/run_selftest.sh" "$@"
  [ -f "$3/selftest/report.json" ] && exit 0
  python3 "$here/prune_missing.py" "$1" || exit 1
done
exit 1
