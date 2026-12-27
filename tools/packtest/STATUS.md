# Workbench 0.1.4 pack tests

## What ran on 2026-12-27

These are disposable Minecraft servers with selected mods. The recipe counts include Minecraft. The fluid test selects one editable input and output per serializer where available.

| Target | Selected mods | Loaded recipes | Fluid edits | Outcome |
| --- | --- | ---: | ---: | --- |
| Forge 1.20.1 | Create 6.0.8, Mekanism 10.4.16.80, PneumaticCraft 6.0.23, KubeJS, Aquaculture, Farmer's Delight | 5,625 | 17 | Datapack and KubeJS passed |
| NeoForge 1.21.1 | Create 6.0.10, PneumaticCraft 8.2.24, Ecologics, Farmer's Delight | 4,413 | 12 | Datapack passed |
| Fabric 1.20.1 | Create Fabric 6.0.8.1 build 1744, Bountiful Fares, Macaw's Furniture | 3,580 | 5 | Datapack passed |
| Fabric 1.21.1 | Bountiful Fares, Ecologics, Farmer's Delight, Macaw's Furniture | 2,772 | No supported fluid machines installed | Item edits passed |
| Forge 1.20.1 fixture | Create, KubeJS, Architectury, Rhino and the local test pack | 2,618 | 7 | Datapack and KubeJS passed |

The fixture registers an item and a bucketless fluid with the ID `kubejs:mp_tea_leaf`. It changes the item in one mixer recipe and the fluid in another, checks a script-only dye recipe, edits a custom stack count and detects two competing iced drinks. After reload, each test checks the edited fields, Undo and Reset. Both 1.21.1 packs also log an unrelated Ecologics pale moss loot table error.

The Fabric 1.20.1 graphical test checked the native Create mixer before and after Save, project export and import, simulation, two Apply revisions and both Undos. It relaunched the game to check persistence, tested a second world for leakage and confirmed that Undo also survived a restart.

On Fabric 1.21.1, the client crafted Bountiful Fares' stew and mushroom stuffed potato with Nature's Spirit desert turnips and shiitakes. It also made four Macaw's Furniture chaise longues with mahogany planks. All three recipes rejected those ingredients before Apply and again after Undo.

The separate [Fabric 26.2 alpha test](fabric26/README.md) passed 11 command checks on a base installation without extra content mods. It checked operator permissions, retained 1,585 recipes and 1,537 items and detected no writes to `.matchpatch`.

Four older snapshots cover another 51,027 recipe entries in offline replay. Their staged totals stayed at 1,226, 1,326, 293 and 881 for Fabric 1.20.1, Fabric 1.21.1, Forge and NeoForge respectively. No bulk selection introduced a new collision. The older snapshots lack fluid registries.

Separately, 18 mod JARs supplied 15,155 typed recipe files. The resource test checked 14,375 item rewrites, 618 named slot edits, 269 editable fluid stacks and nine read-only potion inputs. Those counts include different versions of the same mod. The replacement registry in this test is synthetic.

## Reproduce the checks

Build the relevant workbench JAR first. For offline checks, point `JAVA_HOME` at a JDK 17 installation and use the core classes produced by Gradle.

```bash
tools/packtest/replay.sh before/snapshot.json after/snapshot.json
tools/packtest/replay.sh --recipes 1.20.1 forge /path/to/forge-mods/*.jar
```

For a live check, use an installed test server with `packtest.json`, an accepted EULA and the launcher files produced by this harness. Set `JAVA_HOME` to JDK 17 for Minecraft 1.20.1 or JDK 21 for Minecraft 1.21.1. The Linux runner needs a systemd user session. Pass a new output directory and all the mod JARs to load, including dependencies. Keep the Match & Patch JAR separate.

```bash
tools/packtest/isolated_smoke.sh "$server" "$jar" "$results/ordinary" "$mods"/*.jar

# Forge 1.20.1 with Create, KubeJS, Architectury and Rhino in $fixture_mods
for format in datapack kubejs; do
  MATCHPATCH_FIXTURE=1 MATCHPATCH_FORMAT="$format" tools/packtest/isolated_smoke.sh \
    "$server" "$jar" "$results/fixture-$format" "$fixture_mods"/*.jar
done
```

The runner copies runtime libraries and selected JARs into a fresh loopback-only server. It deletes the disposable world after each run and keeps the mod list, process status, logs and self-test evidence. It requires a clean JVM exit, positive report and step verdicts, and a restored baseline. The older `run_pack.sh` now also checks exit status and the report verdict and retains separate attempt directories.

## Historical notes from 2026-12-09
- Harness: -Dmatchpatch.selftest=<dir> (all 4 loaders) drives the real UI controller headless; tools here install/run/prune/analyze on `ssh server` ~/packtest.
- bmc4 (Modrinth Better MC 4): dropped; needs CurseForge-only Sinytra Connector, crashes headless.
- niche-forge-1.20.1 (264 mods): stopped 2026-12-09 for server reboot; rerun `tools/run_pack.sh packs/niche-forge-1.20.1 matchpatch-forge-1.20.1-0.1.0.jar out/niche-forge-1.20.1 5G` (prune now handles crash reports)
- niche-neoforge-1.21.1 (296), niche-fabric-1.20.1 (272), niche-fabric-1.21.1: installed/installing, queued

### Historical audit from 2026-12-10

The current runner checks the process exit and verdict and retains each attempt. The following notes describe the earlier behavior.

- **Fix false greens before trusting the loader matrix.** `SelfTest.run` writes `report.json` even after an aborted test and exposes the verdict in its top-level boolean `ok`. `run_pack.sh:6` currently exits 0 merely if the file exists; `run_selftest.sh` records the JVM exit in `exit.txt` but returns the final `cat` status. Require a clean process exit **and** valid JSON with `ok == true`; a completed negative report should fail without pruning or retrying. Verify with tiny true/false/malformed/timeout fixtures before another large pack run.
- **Keep failed-attempt evidence.** Each retry passes the same output path to `run_selftest.sh`, which clears it before launching. Use a fresh attempt subdirectory, retaining the exit code, logs, report and exact pruned JAR list; point the final summary at the winning/last attempt. Check a two-attempt fixture keeps both logs. No live pack runs or edits to the harness were made for this audit.
