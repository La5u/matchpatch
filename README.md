# Match & Patch

A native in-game Minecraft modpack compatibility auditor & bulk-patching workbench for:
- **Forge 1.20.1** *(full workbench)*
- **NeoForge 1.21.1** *(full workbench)*
- **Fabric 1.20.1** *(full workbench)*
- **Fabric 1.21.1** *(full workbench)*

Also available as a separate **command-only, read-only alpha**:
- **Fabric 26.2** (`0.1.0-alpha.1`) — operator-only `/mp` / `/matchpatch` live registry and recipe diagnostics with **no graphical UI and no file/world writes yet**.

On the 4 workbench targets (1.20.1 / 1.21.1), install the mod, run `/matchpatch` in-game, and review & fix cross-mod compatibility gaps directly inside Minecraft with real item icons, live crafting/furnace previews, `/reload`, Undo, and zero KubeJS/JSON hand-editing.

## What It Does

1. **Items (Untagged Lookalikes)** — Scans live item registries and tags to detect modded fish, mushrooms, crops, flour, salt, milk, berries, cheese, dough, meat, flowers, planks, and logs missing standard `#forge:` (1.20.1) or `#c:` (1.21.1) tags.
2. **Recipes (Hardcoded Inputs & Manual Editing)** — Flags recipes hardcoding vanilla items (`minecraft:cod`, `minecraft:carrot`, `minecraft:brown_mushroom`, etc.) instead of tags. Preview recipes in real 3×3 crafting table / furnace layouts with live cycling of newly tagged modded items, click any input slot to swap it to a `#tag` or concrete item by hand, and adjust output counts (`1–64`).
3. **Conflicts (Duplicates & Collisions)** — Surfaces cross-mod duplicate items and recipe collisions. When **Almost Unified** is installed, lets you prefer canonical mods directly in `almostunified/unify.json` (1.20.1) or `almostunified/unification/materials.json` (1.21.1), automatically skipping tags AU ignores.
4. **Wood & Decor (Every Compat Integration)** — Shows modded wood sets with 3D plank icons and decor coverage, and edits `config/everycomp-entries.toml` directly in-game (wood toggles + full-name decor mod/block toggles) with automatic backup & Undo.
5. **Drafts, Projects & Export** — Saves drafts with the Save button, exports/imports shareable `.matchpatch.json` projects, and outputs either a standalone **Datapack** (version-aware `pack_format 15` / `48`, including loader-native recipe removal) or **KubeJS** script. Once applied, the generated datapack/KubeJS files run independently of Match & Patch.

## In-Game Usage

### Full workbench targets (1.20.1 / 1.21.1)

Drop the JAR for your loader and Minecraft version into `mods/`:
- **Forge 1.20.1:** `matchpatch-forge-1.20.1-0.1.0.jar`
- **NeoForge 1.21.1:** `matchpatch-neoforge-1.21.1-0.1.0.jar`
- **Fabric 1.20.1:** `matchpatch-fabric-1.20.1-0.1.0.jar` *(requires Fabric API)*
- **Fabric 1.21.1:** `matchpatch-fabric-1.21.1-0.1.0.jar` *(requires Fabric API)*

Run `/matchpatch` (or `/mp`, requires operator level 2) in singleplayer or multiplayer to open the native in-game workbench.

### Fabric 26.2 read-only alpha (command-only)

- **JAR & exact version:** `matchpatch-fabric-26.2-0.1.0-alpha.1.jar` (`0.1.0-alpha.1`, for **Minecraft 26.2** only)
- **Install:** Drop the JAR into `mods/` alongside **Java 25+**, **Fabric Loader `>=0.20.1`**, and **Fabric API** (built against `0.161.1+26.2`).
- **Commands:** Requires operator level 2 (`LEVEL_GAMEMASTERS`). Run `/mp` (or `/matchpatch`) with `status` / `scan`, `diagnose <recipe|item|#tag>`, `trace <item|#tag>`, `sources`, `matrix [modA modB]`, or `conflicts [filter]`. Cached scans invalidate automatically after a successful `/reload`.
- **Limitations:** Unlike the 4 workbench targets above, this alpha is **read-only and command-only** — there is no graphical UI, no datapack applier, no KubeJS export, no companion config editing, no undo/reset, and no disk writes (no `.matchpatch/` reports or drafts). Output is delivered in chat/console and capped in length to prevent oversized messages. Live recipes are inspected via `Recipe.CODEC` for fixed outputs only; dynamic/special recipes have no fixed output, unserializable custom recipes are skipped with warnings, and loot/trades/mining/scripts are not inferred. See [fabric-26.2/README.md](fabric-26.2/README.md) for details.

## Diagnosing compatibility issues

Open **Diagnose** in `/mp`. Type an item ID, recipe ID or `#tag`. Click **All** to cycle between recipes, tags, items, pack layers and loading clues. Scroll the right panel for the evidence behind the selected entry.

- **Recipe** shows the result, overlapping recipes and visible slot alternatives. An empty tag only blocks a slot when no other displayed alternative resolves. **Open recipe** takes you to the editor.
- **Tag** lists resolved members, declared child tags and grids using the tag. Where an equivalent tag is available, **Stage bridge** adds it to the draft for review. Click again to unstage.
- **Item** lists fixed recipes producing the item and grids consuming it directly. Loot, trades, machines and scripts may provide other sources.
- **Pack** shows recipe JSON layers in ascending priority. The final layer has the highest file priority. Conditions and scripts can still change the live result.
- **Log** shows skipped recipes and recognized errors from the server's latest log and most recent crash report. The scanner reads up to 256 KiB from the end of the log and the beginning of the crash report. It sends operators short summaries and recognized identifiers. A historical clue can be stale. Missing clues do not guarantee a healthy pack.

### Operator reports

Commands write Markdown in the world's `.matchpatch/` directory on the server. Each command replaces its previous report. They do not change game data.

| Example | Report | What to look for |
| --- | --- | --- |
| `/mp trace minecraft:crafting_table` | `trace.md` | Routes to an item, alternate inputs and dependency cycles. Also accepts a tag such as `#minecraft:planks`. |
| `/mp sources` | `sources.md` | Consumed inputs without a visible recipe source, and empty tags. Check non-recipe sources before adding a fix. |
| `/mp matrix` | `matrix.md` | Direct item references, duplicate candidates and recipe collisions grouped by namespace pair. |
| `/mp matrix minecraft create` | `matrix.md` | Evidence for one pair. This replaces the full matrix report. |
| `/mp simulate` | `simulation.md` | Predicted recipe collisions, tag size changes, missing inputs, downstream recipes and possible loss of the last fixed recipe for an item. |

For a dry run, stage changes and press **Save** before using `/mp simulate`. It reads the saved recipe and tag plan, excluding unsaved edits and companion configs. The simulation starts with scanned tags and original recipes where available. It cannot fully predict tag removals from a previous patch, runtime scripts or custom machine rules. Check the post-apply verification before distributing a pack.

## Reviewing fixes

Open **Draft → Review** to compare the applied plan with staged changes. The count separates directly edited recipes from other visible recipe grids using changed tags. Hidden inputs and indirect tag links can affect additional recipes. Hover an item or recipe suggestion to see the detector's reasoning. Confidence is a heuristic score, not a measured probability.

## Checking a pack update

1. Run `/mp baseline` before updating. This replaces the previous baseline for the current world.
2. After updating, load the same world and run `/mp compare`. Read `.matchpatch/comparison.md` in the world folder. It lists changed mods, recipes, tags and findings, including ignored ones. The final section checks the active patch against the live registry. A recipe's source JSON changing can trigger a difference even when gameplay is unchanged.
3. Run `/mp report` to generate `.matchpatch/report.md` in that world. It lists findings, ignored IDs, wood coverage gaps, scan warnings and mod versions. Review it before sharing. All files stay on the server.

| Operator command | Effect |
| --- | --- |
| `/mp ignore <id>` | Hide one exact finding using the full ID from the tooltip or report, including punctuation. Ignoring a duplicate group also hides suggestions requiring it. |
| `/mp unignore <id>` | Restore a hidden finding. Use the report's ignored ID list. |
| `/mp target` | List available datapack destinations. |
| `/mp target world` | Select the current world for the next datapack apply. |
| `/mp target <id>` | Select a listed destination. Every destination except `world` affects the whole instance. |

Reopen the workbench after changing settings. Ignore rules persist in the world and leave staged changes and collision checks intact. The datapack selection is shared by operators for the server session. After restart the last applied datapack destination is reused when available. KubeJS scripts always apply instance-wide.

Drafts now live in each world's `.matchpatch/draft.json`. To recover an old instance-wide draft, copy the original `.matchpatch/draft.json` into `matchpatch-projects/` as `legacy.matchpatch.json` and import it in the intended world. Companion configs still belong to the instance. Undo checks the last applied content before restoring changed files. Old `.matchpatch/companion-undo/` backups remain on disk for manual recovery because they do not identify which files changed.

## Repository Layout

- `core/` — Pure Java 17 analyzer, exporters (`DatapackExporter`, `KubeJSExporter`), companion config editors (`EveryCompatConfig`, `AlmostUnifiedConfig`), draft/project persistence, chunked payload codec, loader-agnostic UI engine (`core/ui/`), and JUnit 5 tests.
- `forge-1.20.1/` — Thin Forge 1.20.1 adapter (`UiHost` screen, networking, registry scanner).
- `neoforge-1.21.1/` — Thin NeoForge 1.21.1 adapter.
- `fabric-1.20.1/` — Thin Fabric 1.20.1 adapter (Fabric Loom).
- `fabric-1.21.1/` — Thin Fabric 1.21.1 adapter (Fabric Loom).
- `fabric-26.2/` — Thin Fabric 26.2 command-only read-only alpha adapter (Fabric Loom, Java 25).

## Building from Source

```bash
# Run core unit tests
gradle -p forge-1.20.1 :core:test --no-daemon

# Build each loader JAR
gradle -p forge-1.20.1 build --no-daemon
gradle -p neoforge-1.21.1 build --no-daemon
gradle -p fabric-1.20.1 build --no-daemon
gradle -p fabric-1.21.1 build --no-daemon

# Build Fabric 26.2 read-only alpha JAR (requires Java 25 and Gradle 9.8.2)
gradle -p fabric-26.2 build --no-daemon
```

## Offline replay

After building core, run `tools/packtest/replay.sh before/snapshot.json after/snapshot.json` with JDK 17. Pass snapshots from the loader self-test in chronological order. The runner exercises the scanner, network codec, headless workbench, both exporters when edits are available, reports, comparisons and ignore rules in an isolated temporary world. Actual reload and restart checks require Minecraft.

## 26.2 support & roadmap

**Fabric 26.2 has a command-only, read-only alpha (`0.1.0-alpha.1`).** Full in-game workbench UI, write actions, and NeoForge 26.2 are not available yet.

1. **Read-only Fabric diagnostics (current alpha, `0.1.0-alpha.1`)** — Separate `fabric-26.2/` adapter built on the [26.2 migration notes](https://fabricmc.net/2026/06/15/262.html) with live `Recipe.CODEC` scanning, operator diagnostic commands, and cache invalidation on datapack reload. Next: client sync, graphical workbench UI, and item/recipe rendering checks on the default renderer and, where available, Vulkan.
2. **Shared version profile & live pack verification** — `core` includes a `26.2` version profile ([data pack version 107.1](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-2)) for recipe decoding and simulation. Next: capture actual recipe and tag files from a real 26.2 modpack and compare simulated changes with what Minecraft loads.
3. **Write actions & NeoForge 26.2 (planned)** — Enable datapack writes only after a pack passes bulk selection, manual editing, reload, restart, undo and reset (including a control reload without edits to identify recipes the pack drops on its own). Port the verified test cases to NeoForge 26.2, and verify KubeJS and companion config formats separately before offering those actions.

## AI Disclosure

Most of this mod's code and documentation was written with generative AI coding assistants (Claude, GPT/Codex) under the author's direction. The author reviewed, tested, and tuned it in-game. The project contains no AI-generated images. The mod icon is Minecraft's iron and gold ingot textures, each cut in half and joined. Item and block icons shown in-game are rendered at runtime from Minecraft's textures and the installed mods' own textures.

## License

MIT — see [LICENSE](LICENSE).
