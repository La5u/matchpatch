# Match & Patch

A Minecraft modpack compatibility auditor & bulk-wiring workbench for **Minecraft 1.20.1 (Forge)** and **Minecraft 1.21.1 (NeoForge)**.

Install the mod, run `/matchpatch` in-game, and open the local web UI in your browser to automatically find and fix cross-mod compatibility gaps without writing KubeJS or JSON by hand.

## What It Detects

1. **Untagged Lookalikes** — Modded fish, mushrooms, crops, flour, salt, milk, berries, cheese, dough, meat, planks, and logs missing standard `#forge:` (1.20.1) or `#c:` (1.21.1) tags, using live `FoodProperties` / `DataComponents.FOOD` and smart naming rules.
2. **Hardcoded Recipes** — Modded recipes referencing `minecraft:cod`, `minecraft:brown_mushroom`, `minecraft:milk_bucket`, `minecraft:oak_planks`, or a hardcoded member of a cross-mod duplicate group, with optional output count overrides.
3. **Cross-Mod Duplicates** — Equivalent items from multiple mods (e.g. `create:wheat_flour` + `bakery:flour`) that don't share a unified tag.
4. **Wood & Decor Coverage Matrix** — Wood sets vs. furniture/decor mods, highlighting 0-coverage gaps.

## In-Game Usage

Drop the JAR for your Minecraft version into `mods/`:
- **Forge 1.20.1:** `forge-1.20.1/build/libs/matchpatch-forge-1.20.1-0.1.0.jar`
- **NeoForge 1.21.1:** `neoforge-1.21.1/build/libs/matchpatch-neoforge-1.21.1-0.1.0.jar`

Both `/matchpatch` and its alias `/mp` require operator level 2 and accept the same subcommands.

- `/matchpatch` or `/matchpatch open` — Scans live registries, starts the local web UI on `http://127.0.0.1:18472/`, and prints a clickable link in chat.
- `/matchpatch status` — Shows active URL and gap summary counts.
- `/matchpatch stop` — Stops the embedded HTTP server.

From the web UI, review findings with checkboxes, tweak proportions/conversions, preview the generated **Datapack** (version-aware: `pack_format 15` plural paths for 1.20.1, `pack_format 48` singular paths for 1.21.1) or **KubeJS** files, and click **Apply & /reload in Minecraft**. Once exported, you can even remove Match & Patch from the server—the generated files run independently of Match & Patch.

Applied fixes are saved and restored when you reopen the UI. Choose **This World** for a test save or **Whole Modpack (Global)** when a global loader is available. The UI shows which changes Minecraft confirmed after reloading. Use **Undo Last Apply** to restore the previous plan or **Clear All Applied Fixes** to remove the generated files.

On dedicated servers, the console prints a loopback URL and an SSH tunnel command using the actual bound port. Run the command on your computer, replacing `<server>` with your SSH destination, then open the printed URL locally.

## Repository Layout

- `core/` — Pure Java 17 analyzer, exporters, embedded HTTP server, and JUnit 5 tests.
- `web/` — React 18 + TypeScript + Vite triage UI (also runs standalone in Demo Mode via `npm run dev`).
- `forge-1.20.1/` — Thin Minecraft 1.20.1 Forge bridge (JDK 17).
- `neoforge-1.21.1/` — Thin Minecraft 1.21.1 NeoForge bridge (JDK 21).

## Building from Source

```bash
# 1. Build web UI (bundled into both mod JARs)
cd web && npm install && npm run build

# 2. Test core
cd ../core && GRADLE_OPTS='-Xmx2g' gradle test --no-daemon

# 3. Build Forge 1.20.1 mod (JDK 17)
cd ../forge-1.20.1 && GRADLE_OPTS='-Xmx2g' gradle build --no-daemon

# 4. Build NeoForge 1.21.1 mod (JDK 21)
cd ../neoforge-1.21.1 && GRADLE_OPTS='-Xmx2g' gradle build --no-daemon
```
