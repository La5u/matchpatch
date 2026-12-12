#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
GRADLE_HOME_USER="${GRADLE_HOME_USER:-${HOME}}"

resolve_jdk25() {
  if [[ -n "${JDK25:-}" ]]; then
    printf '%s\n' "$JDK25"
    return 0
  fi
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    printf '%s\n' "$JAVA_HOME"
    return 0
  fi
  local candidate
  for candidate in "$GRADLE_HOME_USER"/.local/jdks/jdk-25*; do
    if [[ -x "$candidate/bin/java" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  if command -v java >/dev/null 2>&1; then
    local java_bin
    java_bin=$(readlink -f "$(command -v java)")
    printf '%s\n' "$(dirname "$(dirname "$java_bin")")"
    return 0
  fi
  return 1
}

JDK25=$(resolve_jdk25 || true)

MODS_DIR=""
OUT_DIR=""
POLYMER_CLIENT_JAR=""
POLYMER_CLIENT_JAR_SHA1="cc990c34111c60c3de127336606f1521a7bc3f81"
HEAP="1536M"
TIMEOUT_SEC="300"
CMD_TIMEOUT_SEC="60"
REBUILD=0
DRY_RUN=0
PROD_JAR=""

usage() {
  cat <<'EOF'
Usage: run-smoketest.sh [options] <matchpatch-fabric-26.2.jar>

Runs a black-box headless Fabric 26.2 GameTest smoke test against the final
Match & Patch production JAR inside an offline bubblewrap sandbox (no EULA,
no public server, no player, no network, cleared environment).

Options:
  --mods-dir <dir>              Additional local mods directory to load with the test
  --polymer-client-jar <path>   Optional local MC 26.2 client JAR for offline Polymer/Polymania tests
                                (verified against exact SHA1 cc990c34111c60c3de127336606f1521a7bc3f81;
                                only that file is copied into temporary WORK_DIR/polymer/cached_client_jars/)
  --out-dir <dir>               Directory to save console.log, smoke-summary.txt, gametest-report.xml
  --heap <size>                 JVM -Xmx heap limit (default: 1536M; keep <= 1800M to stay < 2.5GB RSS)
  --timeout <sec>               Overall process timeout in seconds (default: 300)
  --cmd-timeout <sec>           Per-command async wait timeout in seconds (default: 60)
  --rebuild                     Force re-running Gradle stageRuntime before launch
  --dry-run                     Prepare workspace and print the exact launch command without starting the server
  -h, --help                    Show this help

Environment:
  JDK25                  Path to JDK 25 home (defaults to JAVA_HOME or $HOME/.local/jdks/jdk-25*)
  GRADLE_HOME_USER       Home directory containing .gradle cache for stageRuntime (defaults to $HOME)
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --mods-dir)     MODS_DIR="$2"; shift 2 ;;
    --polymer-client-jar)
      if [[ $# -lt 2 ]]; then
        echo "Error: --polymer-client-jar requires a file path." >&2
        usage >&2
        exit 2
      fi
      POLYMER_CLIENT_JAR="$2"; shift 2 ;;
    --out-dir)      OUT_DIR="$2"; shift 2 ;;
    --heap)         HEAP="$2"; shift 2 ;;
    --timeout)      TIMEOUT_SEC="$2"; shift 2 ;;
    --cmd-timeout)  CMD_TIMEOUT_SEC="$2"; shift 2 ;;
    --rebuild)      REBUILD=1; shift ;;
    --dry-run)      DRY_RUN=1; shift ;;
    -h|--help)      usage; exit 0 ;;
    -*)             echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    *)
      if [[ -n "$PROD_JAR" ]]; then
        echo "Unexpected extra argument: $1" >&2; usage >&2; exit 2
      fi
      PROD_JAR="$1"; shift ;;
  esac
done

if [[ -z "$PROD_JAR" ]]; then
  echo "Error: path to Match & Patch Fabric 26.2 production JAR is required." >&2
  usage >&2
  exit 2
fi

if [[ ! -f "$PROD_JAR" ]]; then
  echo "Error: production JAR not found: $PROD_JAR" >&2
  exit 1
fi
PROD_JAR=$(realpath "$PROD_JAR")

if [[ -n "$MODS_DIR" ]]; then
  if [[ ! -d "$MODS_DIR" ]]; then
    echo "Error: --mods-dir does not exist or is not a directory: $MODS_DIR" >&2
    exit 1
  fi
  MODS_DIR=$(realpath "$MODS_DIR")
fi

if [[ -n "$POLYMER_CLIENT_JAR" ]]; then
  if [[ ! -f "$POLYMER_CLIENT_JAR" ]]; then
    echo "Error: --polymer-client-jar not found or is not a regular file: $POLYMER_CLIENT_JAR" >&2
    exit 1
  fi
  POLYMER_CLIENT_JAR=$(realpath "$POLYMER_CLIENT_JAR")
  if [[ ! -f "$POLYMER_CLIENT_JAR" ]]; then
    echo "Error: --polymer-client-jar resolved path is not a regular file: $POLYMER_CLIENT_JAR" >&2
    exit 1
  fi
  if ! command -v sha1sum >/dev/null 2>&1; then
    echo "Error: sha1sum is required to verify --polymer-client-jar." >&2
    exit 1
  fi
  ACTUAL_POLYMER_SHA1=$(sha1sum -- "$POLYMER_CLIENT_JAR" | awk '{print $1}')
  if [[ "$ACTUAL_POLYMER_SHA1" != "$POLYMER_CLIENT_JAR_SHA1" ]]; then
    echo "Error: --polymer-client-jar SHA1 mismatch: expected ${POLYMER_CLIENT_JAR_SHA1}, got ${ACTUAL_POLYMER_SHA1}" >&2
    exit 1
  fi
fi

if [[ -z "$JDK25" || ! -x "$JDK25/bin/java" ]]; then
  echo "Error: JDK 25 not found (set JDK25=/path/to/jdk-25 or JAVA_HOME)" >&2
  exit 1
fi
JDK25=$(realpath "$JDK25")

if ! command -v bwrap >/dev/null 2>&1; then
  echo "Error: bwrap (bubblewrap) is required and was not found in PATH." >&2
  exit 1
fi

RUNTIME_DIR="$SCRIPT_DIR/build/runtime"
if [[ "$REBUILD" -eq 1 || ! -f "$RUNTIME_DIR/manifest.txt" ]]; then
  GRADLE_BIN=$(echo "$GRADLE_HOME_USER"/.gradle/wrapper/dists/gradle-9.8.2-bin/*/gradle-9.8.2/bin/gradle | awk '{print $1}')
  if [[ ! -x "$GRADLE_BIN" ]]; then
    echo "Error: Gradle 9.8.2 binary not found under $GRADLE_HOME_USER/.gradle/wrapper/dists/" >&2
    exit 1
  fi
  echo "Building & staging offline Fabric 26.2 smoke test runtime..."
  HOME="$GRADLE_HOME_USER" JAVA_HOME="$JDK25" \
    "$GRADLE_BIN" -p "$SCRIPT_DIR" stageRuntime \
    --offline --max-workers=2 --no-daemon \
    -Dorg.gradle.jvmargs=-Xmx1600m \
    -Porg.gradle.java.installations.paths="$JDK25"
fi

HOST_TMP=$(mktemp -d -t matchpatch-f26-smoke.XXXXXX)
WORK_DIR="$HOST_TMP/work"
CONSOLE_LOG="$HOST_TMP/console.log"
cleanup() {
  rm -rf "$HOST_TMP"
}
trap cleanup EXIT

mkdir -p "$WORK_DIR/mods"
WORK_DIR_REAL=$(realpath -e "$WORK_DIR")

if [[ -n "$POLYMER_CLIENT_JAR" ]]; then
  mkdir -p "$WORK_DIR/polymer/cached_client_jars"
  cp -f -- "$POLYMER_CLIENT_JAR" "$WORK_DIR/polymer/cached_client_jars/${POLYMER_CLIENT_JAR_SHA1}.jar"
fi

if [[ -n "$OUT_DIR" ]]; then
  mkdir -p "$OUT_DIR"
  OUT_DIR=$(realpath "$OUT_DIR")
fi

# Verify a path inside the sandboxed work directory is a regular non-symlink file whose
# canonical path stays strictly under $WORK_DIR_REAL (prevents untrusted symlink escapes).
is_safe_work_file() {
  local src="$1"
  [[ -f "$src" && ! -L "$src" ]] || return 1
  local resolved
  resolved=$(realpath -e "$src" 2>/dev/null) || return 1
  [[ "$resolved" == "$WORK_DIR_REAL"/* ]]
}

safe_copy_work_file() {
  local src="$1"
  local dst="$2"
  if is_safe_work_file "$src"; then
    cp -P -f -- "$src" "$dst"
  fi
}

VM_JDK="/opt/jdk25"
VM_RUNTIME="/opt/runtime"
VM_TARGET_JAR="/opt/target/matchpatch.jar"
VM_EXTRA_MODS="/opt/extra-mods"
VM_WORK="/work"

# Stage mods/ using symlinks targeting the JVM-visible sandbox paths
for jar in "$RUNTIME_DIR"/mods/*.jar; do
  base=$(basename "$jar")
  ln -s "$VM_RUNTIME/mods/$base" "$WORK_DIR/mods/$base"
done
ln -s "$VM_TARGET_JAR" "$WORK_DIR/mods/matchpatch-target.jar"

EXTRA_COUNT=0
if [[ -n "$MODS_DIR" ]]; then
  shopt -s nullglob
  for jar in "$MODS_DIR"/*.jar; do
    if [[ "$(realpath "$jar")" == "$PROD_JAR" ]]; then
      continue
    fi
    base=$(basename "$jar")
    lower=$(echo "$base" | tr '[:upper:]' '[:lower:]')
    if [[ "$lower" == fabric-api-*.jar || "$lower" == matchpatch-*.jar ]]; then
      echo "Skipping duplicate mod in --mods-dir: $base (already supplied by harness/target)"
      continue
    fi
    ln -s "$VM_EXTRA_MODS/$base" "$WORK_DIR/mods/$base"
    EXTRA_COUNT=$((EXTRA_COUNT + 1))
  done
  shopt -u nullglob
fi

JAVA_CMD=(
  "$VM_JDK/bin/java"
  "-Xmx${HEAP}"
  "-Xms256M"
  "-XX:MaxMetaspaceSize=384M"
  "-XX:ActiveProcessorCount=2"
  "-XX:+UseG1GC"
  "-XX:+ExitOnOutOfMemoryError"
  "-Djava.awt.headless=true"
  "-Dfabric-api.gametest=true"
  "-Dfabric-api.gametest.filter=matchpatch_smoketest:*"
  "-Dfabric-api.gametest.report-file=${VM_WORK}/gametest-report.xml"
  "-Dmatchpatch.smoketest.summary=${VM_WORK}/smoke-summary.txt"
  "-Dmatchpatch.smoketest.timeoutSeconds=${CMD_TIMEOUT_SEC}"
  "-Dfabric.gameJarPath.server=${VM_RUNTIME}/cp/minecraft-extracted_server.jar"
  "-cp" "${VM_RUNTIME}/cp/*"
  "net.fabricmc.loader.impl.launch.knot.KnotServer"
  "nogui"
)

LAUNCH_CMD=(
  bwrap
  --unshare-all
  --clearenv
  --die-with-parent
  --new-session
  --proc /proc
  --dev /dev
  --tmpfs /tmp
  --ro-bind /usr /usr
)
for sysdir in /lib /lib64 /bin /etc/alternatives /etc/ld.so.cache /etc/ld.so.conf /etc/ld.so.conf.d; do
  if [[ -e "$sysdir" ]]; then
    LAUNCH_CMD+=(--ro-bind "$sysdir" "$sysdir")
  fi
done
LAUNCH_CMD+=(
  --ro-bind "$JDK25" "$VM_JDK"
  --ro-bind "$RUNTIME_DIR" "$VM_RUNTIME"
  --ro-bind "$PROD_JAR" "$VM_TARGET_JAR"
)
if [[ -n "$MODS_DIR" ]]; then
  LAUNCH_CMD+=(--ro-bind "$MODS_DIR" "$VM_EXTRA_MODS")
fi
LAUNCH_CMD+=(
  --bind "$WORK_DIR" "$VM_WORK"
  --chdir "$VM_WORK"
  --setenv HOME "$VM_WORK"
  --setenv TMPDIR /tmp
  --setenv PATH "${VM_JDK}/bin:/usr/bin:/bin"
  --setenv LANG C.UTF-8
  --setenv LC_ALL C.UTF-8
  --
  "${JAVA_CMD[@]}"
)

echo "Target JAR:  $PROD_JAR"
echo "Extra mods:  ${MODS_DIR:-<none>} ($EXTRA_COUNT JARs linked)"
if [[ -n "$POLYMER_CLIENT_JAR" ]]; then
  echo "Polymer JAR: staged into WORK_DIR/polymer/cached_client_jars/${POLYMER_CLIENT_JAR_SHA1}.jar (sha1 verified)"
else
  echo "Polymer JAR: <none>"
fi
echo "Sandbox:     bwrap (--unshare-all, --clearenv, offline)"
echo "JVM limits:  -Xmx${HEAP}, MaxMetaspace 384M, ActiveProcessorCount=2"

if [[ "$DRY_RUN" -eq 1 ]]; then
  echo "Dry-run launch command:"
  printf '  %q' "${LAUNCH_CMD[@]}"
  echo
  exit 0
fi

set +e
timeout "${TIMEOUT_SEC}s" "${LAUNCH_CMD[@]}" < /dev/null > "$CONSOLE_LOG" 2>&1
EXIT_CODE=$?
set -e

if [[ -n "$OUT_DIR" ]]; then
  cp -P -f -- "$CONSOLE_LOG" "$OUT_DIR/console.log" 2>/dev/null || true
  safe_copy_work_file "$WORK_DIR/smoke-summary.txt" "$OUT_DIR/smoke-summary.txt" || true
  safe_copy_work_file "$WORK_DIR/gametest-report.xml" "$OUT_DIR/gametest-report.xml" || true
  safe_copy_work_file "$WORK_DIR/logs/latest.log" "$OUT_DIR/latest.log" || true
  if [[ -d "$WORK_DIR/crash-reports" && ! -L "$WORK_DIR/crash-reports" ]]; then
    mkdir -p "$OUT_DIR/crash-reports"
    while IFS= read -r -d '' crash_file; do
      safe_copy_work_file "$crash_file" "$OUT_DIR/crash-reports/$(basename "$crash_file")" || true
    done < <(find "$WORK_DIR/crash-reports" -maxdepth 1 -type f ! -type l -print0)
  fi
fi

SUMMARY_FILE="$WORK_DIR/smoke-summary.txt"
if is_safe_work_file "$SUMMARY_FILE"; then
  echo "--- smoke-summary.txt ---"
  cat "$SUMMARY_FILE"
else
  echo "No safe smoke-summary.txt produced (exit code $EXIT_CODE). Tail of console.log:" >&2
  tail -n 40 "$CONSOLE_LOG" >&2 || true
fi

if [[ "$EXIT_CODE" -ne 0 ]]; then
  echo "Smoke test process exited with code $EXIT_CODE." >&2
  exit "$EXIT_CODE"
fi

if ! is_safe_work_file "$SUMMARY_FILE" || ! grep -qx 'result=PASS' "$SUMMARY_FILE" 2>/dev/null; then
  echo "Smoke test did not report result=PASS." >&2
  exit 1
fi

echo "Fabric 26.2 headless smoke test PASSED."
