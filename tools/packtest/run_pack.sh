#!/usr/bin/env bash
# run_pack.sh <server dir> <jar> <out dir> [heap]
set -uo pipefail
here=$(dirname "$(realpath "$0")")
root=$(realpath -m "$3")
mkdir -p "$root" || exit 1
run=$(mktemp -d "$root/run.XXXXXXXX") || exit 1
for try in $(seq 1 15); do
  attempt="$run/attempt-$try"
  mkdir -p "$attempt" || exit 1
  printf '%s\n' "$attempt" > "$root/latest-attempt.txt" || exit 1
  "$here/run_selftest.sh" "$1" "$2" "$attempt" "${4:-5G}"
  code=$?
  report="$attempt/selftest/report.json"
  if [ -e "$report" ]; then
    [ "$code" -eq 0 ] || exit 1
    python3 -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1])).get("ok") is True else 1)' "$report"
    exit $?
  fi
  [ "$code" -ne 0 ] && [ "$code" -ne 124 ] && [ "$code" -ne 137 ] && [ "$try" -lt 15 ] || exit 1
  python3 "$here/prune_missing.py" "$1" "$attempt" | tee "$attempt/prune.log" || exit 1
done
exit 1
