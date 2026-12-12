# Fabric 26.2 Headless Integration Smoke Test

Standalone black-box smoke test harness for the production Match & Patch Fabric 26.2 JAR.
Uses Minecraft 26.2 `GameTestServer` via Fabric API's `fabric-gametest-api-v1` (no EULA prompt,
no public server socket, no player, completely offline).

## What It Checks

1. `matchpatch` mod is loaded by Fabric Loader 0.20.1 on Minecraft 26.2.
2. `/matchpatch` and `/mp` commands are registered with the exact read-only alpha subcommands
   (`status`, `scan`, `diagnose`, `trace`, `sources`, `conflicts`, `matrix`) and no mutation commands.
3. Permission gating: operator (`LEVEL_GAMEMASTERS`) sources can run `/mp` and `/matchpatch`, while
   lower-permission sources (`NO_PERMISSIONS`, `ALL`, `MODERATOR`) are denied.
4. Executes all read-only commands and `/matchpatch` alias without a player (handling both sync and
   async worker responses) and asserts meaningful domain responses (no digit or saved-file fallbacks):
   - `/mp status` and `/matchpatch status`
   - `/mp scan`
   - `/mp diagnose minecraft:cake`
   - `/mp diagnose #minecraft:planks` and `/matchpatch diagnose #minecraft:planks` (validated against the live server item registry oracle: exact resolved member count and lexicographically first tag member, so modded packs like Polymania where non-vanilla planks sort ahead of `minecraft:*` are checked accurately)
   - `/mp trace minecraft:crafting_table`
   - `/mp sources`
   - `/mp conflicts` and `/mp conflicts minecraft`
   - `/mp matrix`
5. Asserts zero mutation and zero `.matchpatch` writes: recipe count, item registry count,
   world `datapacks/`, `config/`, and absence of `.matchpatch/` under world or run directory.

## Usage

After building the production JAR (`fabric-26.2/build/libs/matchpatch-fabric-26.2-*.jar`):

```bash
# Offline bubblewrap (bwrap) sandbox, < 2.5GB RAM
./tools/packtest/fabric26/run-smoketest.sh /path/to/matchpatch-fabric-26.2.jar

# With additional local content mods, offline Polymer client JAR cache (Polymania), and saved artifacts
./tools/packtest/fabric26/run-smoketest.sh \
  --mods-dir /path/to/extra-mods \
  --polymer-client-jar /path/to/26.2-client.jar \
  --out-dir out/smoke-f26 \
  /path/to/matchpatch-fabric-26.2.jar

# Print the exact sandboxed java command without starting the server
./tools/packtest/fabric26/run-smoketest.sh --dry-run /path/to/matchpatch-fabric-26.2.jar
```

## Build & Sandbox Details

- First run (or `--rebuild`) compiles the harness and stages minimal offline runtime dependencies
  under `tools/packtest/fabric26/build/runtime/{cp,mods}/` from locally cached Gradle artifacts
  (`$HOME/.gradle`, JDK 25, Gradle 9.8.2, `--offline`).
- Inside `bwrap --unshare-all --clearenv`, only JDK 25, `build/runtime/`, the target JAR, optional
  `--mods-dir`, and a fresh temporary `/work` directory are mounted; no host auth or environment
  variables are inherited, and copied output files are validated against untrusted symlinks.
- Optional `--polymer-client-jar <path>` verifies the file's exact SHA1
  (`cc990c34111c60c3de127336606f1521a7bc3f81`) and copies only that single file into the temporary
  `WORK_DIR/polymer/cached_client_jars/cc990c34111c60c3de127336606f1521a7bc3f81.jar` before startup
  for offline Polymania tests (without mounting the source directory into the sandbox).
- Resources are bounded with `-Xmx1536M -XX:MaxMetaspaceSize=384M -XX:ActiveProcessorCount=2
  -XX:+ExitOnOutOfMemoryError` to stay well below 2.5GB RSS.
