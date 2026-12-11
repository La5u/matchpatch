# Match & Patch

A native in-game Minecraft modpack compatibility auditor & bulk-patching workbench for:
- **Forge 1.20.1**
- **NeoForge 1.21.1**
- **Fabric 1.20.1**
- **Fabric 1.21.1**

Install the mod, run `/matchpatch` in-game, and review & fix cross-mod compatibility gaps directly inside Minecraft with real item icons, live crafting/furnace previews, `/reload`, Undo, and zero KubeJS/JSON hand-editing.

## What It Does

1. **Items (Untagged Lookalikes)** — Scans live item registries and tags to detect modded fish, mushrooms, crops, flour, salt, milk, berries, cheese, dough, meat, flowers, planks, and logs missing standard `#forge:` (1.20.1) or `#c:` (1.21.1) tags.
2. **Recipes (Hardcoded Inputs & Manual Editing)** — Flags recipes hardcoding vanilla items (`minecraft:cod`, `minecraft:carrot`, `minecraft:brown_mushroom`, etc.) instead of tags. Preview recipes in real 3×3 crafting table / furnace layouts with live cycling of newly tagged modded items, click any input slot to swap it to a `#tag` or concrete item by hand, and adjust output counts (`1–64`).
3. **Conflicts (Duplicates & Collisions)** — Surfaces cross-mod duplicate items and recipe collisions. When **Almost Unified** is installed, lets you prefer canonical mods directly in `almostunified/unify.json` (1.20.1) or `almostunified/unification/materials.json` (1.21.1), automatically skipping tags AU ignores.
4. **Wood & Decor (Every Compat Integration)** — Shows modded wood sets with 3D plank icons and decor coverage, and edits `config/everycomp-entries.toml` directly in-game (wood toggles + full-name decor mod/block toggles) with automatic backup & Undo.
5. **Drafts, Projects & Export** — Auto-saves drafts, exports/imports shareable `.matchpatch.json` projects, and outputs either a standalone **Datapack** (version-aware `pack_format 15` / `48`, including loader-native recipe removal) or **KubeJS** script. Once applied, the generated datapack/KubeJS files run independently of Match & Patch.

## In-Game Usage

Drop the JAR for your loader and Minecraft version into `mods/`:
- **Forge 1.20.1:** `matchpatch-forge-1.20.1-0.1.0.jar`
- **NeoForge 1.21.1:** `matchpatch-neoforge-1.21.1-0.1.0.jar`
- **Fabric 1.20.1:** `matchpatch-fabric-1.20.1-0.1.0.jar` *(requires Fabric API)*
- **Fabric 1.21.1:** `matchpatch-fabric-1.21.1-0.1.0.jar` *(requires Fabric API)*

Run `/matchpatch` (or `/mp`, requires operator level 2) in singleplayer or multiplayer to open the native in-game workbench.

## Repository Layout

- `core/` — Pure Java 17 analyzer, exporters (`DatapackExporter`, `KubeJSExporter`), companion config editors (`EveryCompatConfig`, `AlmostUnifiedConfig`), draft/project persistence, chunked payload codec, loader-agnostic UI engine (`core/ui/`), and 270 JUnit 5 tests.
- `forge-1.20.1/` — Thin Forge 1.20.1 adapter (`UiHost` screen, networking, registry scanner).
- `neoforge-1.21.1/` — Thin NeoForge 1.21.1 adapter.
- `fabric-1.20.1/` — Thin Fabric 1.20.1 adapter (Fabric Loom).
- `fabric-1.21.1/` — Thin Fabric 1.21.1 adapter (Fabric Loom).

## Building from Source

```bash
# Run core unit tests (270 tests)
gradle -p forge-1.20.1 :core:test --no-daemon

# Build each loader JAR
gradle -p forge-1.20.1 build --no-daemon
gradle -p neoforge-1.21.1 build --no-daemon
gradle -p fabric-1.20.1 build --no-daemon
gradle -p fabric-1.21.1 build --no-daemon
```

## AI Disclosure

Most of this mod's code and documentation was written with generative AI coding assistants (Claude, GPT/Codex) under the author's direction. The author reviewed, tested, and tuned it in-game. The project contains no AI-generated images. The mod icon is Minecraft's iron and gold ingot textures, each cut in half and joined. Item and block icons shown in-game are rendered at runtime from Minecraft's textures and the installed mods' own textures.

## License

MIT — see [LICENSE](LICENSE).
