# Match & Patch

Match & Patch finds Minecraft mod conflicts and lets you edit recipes and tags in batches.

## What It Does

1. **Items** finds modded food, crops, flowers and wood missing standard `#forge:` (1.20.1) or `#c:` (1.21.1) tags.
2. **Recipes** flags hardcoded ingredients like `minecraft:cod`. Swap specific items for tags, edit an individual slot or adjust an output count. Supported machine recipes also have separate fluid inputs, outputs and amounts.
3. **Conflicts** lists duplicate items and recipe collisions. Choose preferred mods in Almost Unified’s `almostunified/unify.json` (1.20.1) or `almostunified/unification/materials.json` (1.21.1). Ignored tags stay untouched.
4. **Wood & Decor** shows decor coverage by wood set. Toggle Every Compat woods and blocks in `config/everycomp-entries.toml` with automatic backups and Undo.
5. **Drafts, Projects & Export** saves drafts and shares `.matchpatch.json` projects. Export a standalone datapack (format 15 or 48, with loader-native recipe removal) or KubeJS script. Apply changes, run `/reload` or undo edits in game.

## In-Game Usage

### Full workbench targets (1.20.1 / 1.21.1)

Drop the JAR for your loader and Minecraft version into `mods/`. Use the same version on the server and the operator's client.

| Target | Workbench JAR |
| --- | --- |
| Forge 1.20.1 | `matchpatch-forge-1.20.1-0.1.4.jar` |
| NeoForge 1.21.1 | `matchpatch-neoforge-1.21.1-0.1.4.jar` |
| Fabric 1.20.1 with Fabric API | `matchpatch-fabric-1.20.1-0.1.4.jar` |
| Fabric 1.21.1 with Fabric API | `matchpatch-fabric-1.21.1-0.1.4.jar` |

Run `/matchpatch` (or `/mp`, requires operator level 2) in singleplayer or multiplayer to open the native in-game workbench, or set a key for it in Controls.

Ctrl+Z and Ctrl+Y undo and redo edits, Ctrl+F searches, Ctrl+S saves the draft and Ctrl+C copies the ID under the mouse. Shift+click selects a range, and the arrow keys and Enter work in the main list of every tab except Draft.

### Editing recipes

Search **Recipes** for `oak planks`. A heading such as **Oak Planks → any planks (16 recipes)** describes the change for the indented rows below it. Hover to check the tag ID. Tick the heading to stage the whole group, or tick individual rows. **Draft → Review** shows the changes before you apply them.

For machines, search for `fluid`, a recipe ID such as `create:mixing/tea`, or a fluid ID. Click a blue input or output row under the preview. Choose a fluid, type a positive whole amount and press **Stage**. You can also change just the amount. Inputs can use a nonempty fluid tag. Outputs require a specific fluid. Check the tag's members before choosing it. For example, some Create packs include milk and chocolate in `#minecraft:water`.

| Machine recipes with editable plain fluid stacks | Tested loaders | Amount |
| --- | --- | --- |
| Create mixing, filling, emptying and compacting | Forge 1.20.1, NeoForge 1.21.1 | mB |
| Create Fabric mixing, filling, emptying and compacting | Fabric 1.20.1 | droplets |
| Mekanism evaporation, reaction, washing and separation | Forge 1.20.1 | mB |
| PneumaticCraft fluid mixer, heat frame cooling, thermo plant and refinery | Forge 1.20.1, NeoForge 1.21.1 | mB |

Match & Patch keeps the recipe's native units. One bucket is 1,000 mB or 81,000 Create Fabric droplets. A bucket icon is optional. Items and fluids can share an ID and still be edited separately.

Mekanism crushing, enriching and reaction recipes keep their item quantities when you replace the item slot. PneumaticCraft thermo plants also expose their nested item input. A **JSON preview** shows the declared item when a machine reports no fixed item output. Its count stays locked.

The editor only writes fluid fields it recognizes for the loader. Filtered potion stacks, NBT or component predicates and unfamiliar fluid layouts stay read-only. Gas and slurry fields are preserved. For a script-only recipe without source JSON, check the script that registers it. The workbench can still show the ingredients Minecraft exposes.

### Fabric 26.2 read-only alpha (command-only)

- **JAR & exact version:** `matchpatch-fabric-26.2-0.1.0-alpha.1.jar` (`0.1.0-alpha.1`, for **Minecraft 26.2** only)
- **Install:** Drop the JAR into `mods/` alongside **Java 25+**, **Fabric Loader `>=0.20.1`**, and **Fabric API** (built against `0.161.1+26.2`).
- **Commands:** Requires operator level 2 (`LEVEL_GAMEMASTERS`). Run `/mp` (or `/matchpatch`) with `status` / `scan`, `diagnose <recipe|item|#tag>`, `trace <item|#tag>`, `sources`, `matrix [modA modB]`, or `conflicts [filter]`. Cached scans invalidate automatically after a successful `/reload`.
- **Limits**. Results appear in chat or console and may be truncated. The alpha has no GUI or disk writes, including reports, drafts, config edits and exports. It reads fixed recipe outputs via `Recipe.CODEC`, warns on unserializable recipes and skips dynamic outputs, loot, trades, mining and scripts. See [fabric-26.2/README.md](fabric-26.2/README.md).

## Diagnosing compatibility issues

Open **Diagnose** in `/mp`. Type a recipe, item or fluid ID, or a `#tag`. Click **All** to cycle through the filters. Scroll the right panel for the evidence behind the selected entry.

- **Recipe** shows the result, overlapping recipes and visible slot alternatives. An empty tag only blocks a slot when no other displayed alternative resolves. **Open recipe** takes you to the editor.
- **Tag** lists resolved members, declared child tags and grids using the tag. Where an equivalent tag is available, **Stage bridge** adds it to the draft for review. Click again to unstage.
- **Item** lists fixed recipes producing the item and grids consuming it directly. Loot, trades, machines and scripts may provide other sources.
- **Fluid** lists recipes that make or use the fluid, including inputs that accept it through a tag. **Find recipes** opens matching recipes. A fluid tag and an item tag with the same name have separate member lists.
- **Pack** shows recipe JSON layers in ascending priority. The final layer has the highest file priority. Conditions and scripts can still change the live result.
- **Log** shows skipped recipes and recognized errors from the server's latest log and most recent crash report. The scanner reads up to 256 KiB from the end of the log and the beginning of the crash report. It sends operators short summaries and recognized identifiers. A historical clue can be stale. Missing clues do not guarantee a healthy pack.

### Operator reports

Commands write Markdown in the world's `.matchpatch/` directory on the server. Each command replaces its previous report. They do not change game data.

| Example | Report | What to look for |
| --- | --- | --- |
| `/mp trace minecraft:crafting_table` | `trace.md` | Routes to an item, alternate inputs and dependency cycles. Also accepts a tag such as `#minecraft:planks`. |
| `/mp sources` | `sources.md` | Consumed items without a visible recipe source, unresolved fluids and empty tags. Check non-recipe sources before adding a fix. |
| `/mp matrix` | `matrix.md` | Direct item references, duplicate candidates and recipe collisions grouped by namespace pair. |
| `/mp matrix minecraft create` | `matrix.md` | Evidence for one pair. This replaces the full matrix report. |
| `/mp simulate` | `simulation.md` | Predicted recipe collisions, tag size changes, missing inputs, downstream uses of items and fluids, and the loss of a visible recipe source. |

For a dry run, stage changes and press **Save** before using `/mp simulate`. It reads the saved recipe and tag plan, excluding unsaved edits and companion configs. The simulation starts with scanned tags and original recipes where available. It cannot fully predict tag removals from a previous patch, runtime scripts or custom machine rules. Check the post-apply verification before distributing a pack.

## Reviewing fixes

Open **Draft → Review** to compare the applied plan with staged changes. The count separates directly edited recipes from other visible recipe grids using changed tags. Hidden inputs and indirect tag links can affect additional recipes. Hover an item or select a recipe to see the detector's reasoning. The confidence score, shown below 85%, comes from detection rules. It has no probability calibration.

## Checking a pack update

1. Run `/mp baseline` before updating. This replaces the previous baseline for the current world.
2. After updating, load the same world and run `/mp compare`. Read `.matchpatch/comparison.md` in the world folder. It lists changed mods, recipes, tags and findings, including ignored ones. The final section checks the active patch against the live registry. A recipe's source JSON changing can trigger a difference even when gameplay is unchanged.
3. Run `/mp report` to generate `.matchpatch/report.md` in that world. It lists findings, ignored IDs, wood coverage gaps, scan warnings and mod versions. Review it before sharing. All files stay on the server.

| Operator command | Effect |
| --- | --- |
| `/mp ignore <id>` | Hide one exact finding using the full ID from `/mp report`, including punctuation. Ignoring a duplicate group also hides suggestions requiring it. |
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
- `fabric-26.2/` — Fabric Loom adapter for Java 25.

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

To check recipe JSON directly, run `tools/packtest/replay.sh --recipes 1.20.1 forge /path/to/mods/*.jar`. This reads resources with a synthetic registry. See the [pack tests](tools/packtest/STATUS.md) for running a real server with a custom KubeJS item and fluid sharing one ID.

## 26.2 support & roadmap

1. Follow the [26.2 migration notes](https://fabricmc.net/2026/06/15/262.html) for client sync and the workbench UI. Check item and recipe rendering on the default renderer and Vulkan where available.
2. **Shared version profile & live pack verification** — `core` includes a `26.2` version profile ([data pack version 107.1](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-2)) for recipe decoding and simulation. Next: capture actual recipe and tag files from a real 26.2 modpack and compare simulated changes with what Minecraft loads.
3. **Write actions & NeoForge 26.2 (planned)** — Enable datapack writes only after a pack passes bulk selection, manual editing, reload, restart, undo and reset (including a control reload without edits to identify recipes the pack drops on its own). Port the verified test cases to NeoForge 26.2, and verify KubeJS and companion config formats separately before offering those actions.

## AI Disclosure

Most of this mod's code and documentation was written with generative AI coding assistants (Claude, GPT/Codex) under the author's direction. The author reviewed, tested, and tuned it in-game. The project contains no AI-generated images. The mod icon is Minecraft's iron and gold ingot textures, each cut in half and joined. Item and block icons shown in-game are rendered at runtime from Minecraft's textures and the installed mods' own textures.

## License

MIT — see [LICENSE](LICENSE).
