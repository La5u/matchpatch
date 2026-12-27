#!/usr/bin/env bash
# Run one selftest with selected mod JARs in a disposable copy of an installed test server.
# Usage: isolated_smoke.sh <server> <matchpatch jar> <new output dir> [mod.jar ...]
# MATCHPATCH_FIXTURE=1 enables the Forge 1.20.1 Create + KubeJS test pack.
# MATCHPATCH_FORMAT=kubejs forces the KubeJS workbench format on each Apply.
set -euo pipefail
(( $# >= 3 )) || { echo "Expected server, Match & Patch jar, new output directory and optional mods" >&2; exit 2; }
base=$(realpath "$1")
jar=$(realpath "$2")
out=$(realpath -m "$3")
shift 3
grep -q '^eula=true' "$base/eula.txt" || { echo "Use an existing EULA-accepted test server." >&2; exit 1; }
read -r loader version < <(python3 -c 'import json,sys; p=json.load(open(sys.argv[1])); print(p["loader"],p["mc"])' "$base/packtest.json")
case "$version" in
    1.20.1) java=17 ;;
    1.21.1) java=21 ;;
    *) echo "Unsupported test server $version" >&2; exit 1 ;;
esac
mkdir -- "$out"
game=$(mktemp -d "$out/game.XXXXXXXX")
trap 'rm -r -- "$game"' EXIT
mkdir "$game/mods"
cp -rL -- "$base/libraries" "$base/eula.txt" "$game/"
cp -- "$jar" "$@" "$game/mods/"
find "$game/mods" -maxdepth 1 -name '*.jar' -printf '%f\n' | sort > "$out/mods.txt"
cat > "$game/server.properties" <<'PROPERTIES'
server-ip=127.0.0.1
server-port=0
white-list=true
enable-rcon=false
view-distance=3
simulation-distance=3
level-type=minecraft:flat
generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}
generate-structures=false
spawn-animals=false
spawn-monsters=false
PROPERTIES
args=(-Xms512m -Xmx3G -XX:ActiveProcessorCount=2 -XX:+ExitOnOutOfMemoryError "-Dmatchpatch.selftest=$out/selftest")
if [[ -n ${MATCHPATCH_FORMAT:-} ]]; then
    [[ $MATCHPATCH_FORMAT == kubejs || $MATCHPATCH_FORMAT == datapack ]] || exit 2
    args+=("-Dmatchpatch.selftest.format=$MATCHPATCH_FORMAT")
fi
if [[ ${MATCHPATCH_FIXTURE:-0} == 1 ]]; then
    [[ $loader == forge && $version == 1.20.1 ]] || { echo "Fixture requires Forge 1.20.1" >&2; exit 2; }
    fixture="$(dirname "$0")/fixture-forge"
    cp -r -- "$fixture/kubejs" "$game/"
    mkdir -p "$game/world/datapacks"
    cp -r -- "$fixture/pack" "$game/world/datapacks/mp-fixture"
    args+=(-Dmatchpatch.selftest.recipe=matchpatch_test:leaf_bundle -Dmatchpatch.selftest.mixedRecipe=matchpatch_test:tea_biscuit
        -Dmatchpatch.selftest.fluidRecipe=matchpatch_test:herbal_tea -Dmatchpatch.selftest.fluidResult=kubejs:mp_tea_leaf)
fi
jdk=${JAVA_HOME:-"$HOME/.local/jdks/jdk-$java"}
case "$loader" in
    fabric)
        cp -rL -- "$base/server.jar" "$base/versions" "$game/"
        mkdir "$game/.fabric"
        cp -rL -- "$base/.fabric/server" "$game/.fabric/"
        command=("$jdk/bin/java" "${args[@]}" -jar server.jar nogui) ;;
    forge|neoforge)
        cp -- "$base/run.sh" "$game/"
        printf '"%s"\n' "${args[@]}" > "$game/user_jvm_args.txt"
        command=(env PATH="$jdk/bin:$PATH" bash run.sh nogui) ;;
    *) echo "Unknown loader $loader" >&2; exit 1 ;;
esac
cd "$game"
echo "Starting $loader $version in a fresh world. Log at $out/console.log"
code=0
timeout --kill-after=30s 12m systemd-run --user --scope --quiet -p MemoryMax=5G -p MemorySwapMax=0 \
    "${command[@]}" </dev/null > "$out/console.log" 2>&1 || code=$?
printf '%s\n' "$code" > "$out/exit.txt"
if [[ -f logs/latest.log ]]; then cp logs/latest.log "$out/"; fi
if [[ -d crash-reports ]]; then cp -r crash-reports "$out/"; fi
if ((code != 0)) || [[ ! -s $out/selftest/report.json ]]; then
    tail -40 "$out/console.log" >&2
    exit 1
fi
python3 - "$out" "${MATCHPATCH_FIXTURE:-0}" <<'PY'
import json, pathlib, sys
root = pathlib.Path(sys.argv[1])
report = json.loads((root / "selftest/report.json").read_text())
for step in report["steps"]:
    print(step["name"], step["ok"], step["message"])
    if not step["ok"] or step["name"] == "scan":
        print(*step["details"], sep="\n")
if report.get("ok") is not True or not report["steps"] or any(step["ok"] is not True for step in report["steps"]):
    sys.exit("Selftest failed")
if not any(s["name"] == "reset" and s["message"] == "original state restored" for s in report["steps"]):
    sys.exit("Selftest did not restore the original state")
if sys.argv[2] == "1":
    snapshot = json.loads((root / "selftest/snapshot.json").read_text())
    items = {item["id"] for item in snapshot["items"]}
    recipes = {recipe["id"]: recipe for recipe in snapshot["recipes"]}
    def require(ok, message):
        if not ok:
            sys.exit(message)
    leaf = "kubejs:mp_tea_leaf"
    require(leaf in items, "Missing scripted item")
    require(snapshot["fluids"]["buckets"].get(leaf) == "minecraft:air", "Missing bucketless scripted fluid")
    biscuit = recipes["matchpatch_test:tea_biscuit"]
    require(any(ref["value"] == leaf for ref in biscuit["ingredients"])
            and json.loads(biscuit["rawJson"])["ingredients"][1]["fluid"] == leaf, "Missing shared-ID input")
    require(snapshot["fluids"]["tags"]["matchpatch_test:brewing_water"] == ["minecraft:water"], "Missing fluid tag")
    dye = recipes["matchpatch_test:scripted_dye"]
    require(dye["resultItem"] == "minecraft:green_dye" and not dye["rewritable"]
            and any(ref["value"] == leaf for ref in dye["ingredients"]), "Incorrect runtime-only recipe")
    require(recipes["matchpatch_test:leaf_bundle"]["resultItem"] == leaf, "Missing item result")
    require(any(ref["value"] == leaf for ref in recipes["matchpatch_test:herbal_tea"]["ingredients"]), "Missing custom input")
    edits = {step["name"]: step["message"] for step in report["steps"]}
    require("output +1 in matchpatch_test:leaf_bundle" in edits["manual recipe edit"], "Missing custom count edit")
    require("slot -> #minecraft:planks" in edits["mixed recipe edit"], "Missing shared-ID item edit")
    for edit in ("in 134 #matchpatch_test:brewing_water", "out 319 " + leaf):
        require("matchpatch_test:herbal_tea " + edit in edits["fluid recipe edit"], "Missing custom fluid " + edit)
    audit = json.loads((root / "selftest/audit.json").read_text())
    iced = {"matchpatch_test:iced_chocolate", "matchpatch_test:iced_tea"}
    require(any({c["recipeA"], c["recipeB"]} == iced and "88 mB minecraft:water" in c["conflictingInput"]
                for c in audit["recipeCollisions"]), "Missed a fluid conflict")
    require(any("disabled " + recipe in edits["disable conflicting recipe"] for recipe in iced),
            "Expected one of the competing mixer recipes to be disabled")
    print("Verified a shared item/fluid ID without a bucket, script-only recipe, fluid tag, custom edits and mixer conflict.")
if any(name.startswith(("create-1.", "create-fabric-")) for name in (root / "mods.txt").read_text().splitlines()):
    fluid = next(s for s in report["steps"] if s["name"] == "fluid recipe edit")
    if not fluid["ok"] or "APPLY" not in fluid["message"]:
        sys.exit("Create installed but no successful fluid edit")
PY
