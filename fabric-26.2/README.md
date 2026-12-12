# Match & Patch for Fabric 26.2 (Read-Only Alpha)

Read-only live registry and recipe diagnostics for Minecraft 26.2 on Fabric (Java 25).

## Commands

All commands require operator permission level 2 (`LEVEL_GAMEMASTERS`). Both `/matchpatch` and `/mp` are registered.

- `/mp` or `/mp status` / `/mp scan` — Scan live registries (`BuiltInRegistries.ITEM`, item tags, `RecipeManager` via `Recipe.CODEC`, and pack layers) and print a compatibility summary.
- `/mp diagnose <recipe|item|#tag>` — Inspect a recipe (type, fixed result, ingredients, pack override stack, collisions, hardcoded inputs), item (tags, producers, consumers, lookalike/duplicate findings), or `#tag` (resolved members, broken/nested declarations, recipe uses).
- `/mp trace <item|#tag>` — Trace fixed-output recipe dependency chains for an item or tag.
- `/mp sources` — List empty ingredient tags, direct item inputs without a fixed recipe producer, and tags with no fixed recipe for any member.
- `/mp matrix [modA modB]` — Show cross-mod recipe reference, duplicate, and collision counts, or inspect one mod pair in detail.
- `/mp conflicts [filter]` — List detected recipe input collisions, optionally filtered by mod, recipe, or item substring.

Heavy analysis runs on a dedicated background worker thread using a cached snapshot so repeated diagnostic queries do not stall the server tick thread. The cache is invalidated automatically after a successful `/reload`, and `/mp scan` (or `/mp status`) forces a fresh scan on demand. Chat responses are capped in line count and total character length to prevent oversized messages from modded data.

## Limitations

- **Read-only**: No datapack applier, no world/config writes, no undo/reset, and no KubeJS export in this iteration. Write actions remain disabled until live 26.2 write verification is completed.
- **No graphical UI yet**: Diagnostics are delivered via operator commands in chat/console.
- **Fixed recipe results only**: Live recipes are inspected through `Recipe.CODEC` with registry serialization ops. Special/dynamic recipes without a fixed `result` are indexed with no fixed output, and unserializable custom recipes are skipped with warnings in `/mp status` and the server log.
- **Evidence scope**: Recipe traces and source checks reflect fixed recipe outputs and visible ingredients only; loot tables, mining, trades, and scripted/runtime behaviors are not inferred.
