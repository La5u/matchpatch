#!/usr/bin/env bash
# Run after building core with Java 17. Pass one or more selftest/snapshot.json files.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
jdk=${JAVA_HOME:+$JAVA_HOME/bin/}
shopt -s nullglob
gson=("${GRADLE_USER_HOME:-$HOME/.gradle}"/caches/modules-2/files-2.1/com.google.code.gson/gson/2.10.1/*/gson-2.10.1.jar)
if [[ ! -d "$root/core/build/classes/java/main" || ${#gson[@]} -eq 0 ]]; then
    echo "Build core before running the replay." >&2
    exit 1
fi
classpath="$root/core/build/classes/java/main:${gson[0]}:$scratch"
"${jdk}javac" -cp "$classpath" -d "$scratch" "$root/tools/packtest/Replay.java" &&
    "${jdk}java" -Xmx1450m -XX:ActiveProcessorCount=2 -Djava.io.tmpdir="$scratch" -cp "$classpath" \
        dev.lasu.matchpatch.core.selftest.Replay "$scratch" "$@"
