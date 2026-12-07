# Match & Patch Architecture & Data Contract

**Mod ID:** `matchpatch`
**Package:** `dev.lasu.matchpatch`
**Supported Targets:** Minecraft `1.20.1` (Forge) & Minecraft `1.21.1` (NeoForge)
**Model:** Hybrid — thin in-game bridge mod + embedded HTTP server + bundled static Web UI.

## Modules

1. `core/` — Pure Java 17 (zero Minecraft deps). Models, 4 gap detectors, Datapack & KubeJS exporters, embedded `com.sun.net.httpserver.HttpServer`.
2. `web/` — React 18 + TypeScript + Vite static SPA. Built into `web/dist/` and bundled into mod JARs at `assets/matchpatch/web/`.
3. `forge-1.20.1/` — Thin Forge 1.20.1 mod (JDK 17). Extracts live registries, hosts `CompatHttpServer`, applies datapack/KubeJS & runs `/reload`.
4. `neoforge-1.21.1/` — Thin NeoForge 1.21.1 mod (JDK 21). Same bridge for 1.21.1 (`DataComponents.FOOD`, `pack_format: 48`, singular `tags/item` & `recipe`).

## Core Data Models (`dev.lasu.matchpatch.core.model`)

### `RegistrySnapshot`
```json
{
  "mcVersion": "1.20.1",
  "loader": "forge",
  "tagNamespace": "forge",
  "generatedAt": "2026-12-06T18:00:00Z",
  "mods": [
    { "modId": "aquaculture", "name": "Aquaculture 2", "version": "2.5.5" }
  ],
  "items": [
    {
      "id": "aquaculture:atlantic_cod",
      "modId": "aquaculture",
      "displayName": "Atlantic Cod",
      "isFood": true,
      "nutrition": 2,
      "saturation": 0.1,
      "isBlockItem": false,
      "tags": ["minecraft:fishes"]
    }
  ],
  "tags": {
    "forge:raw_fishes": ["minecraft:cod", "minecraft:salmon"]
  },
  "recipes": [
    {
      "id": "farmersdelight:cooking/fish_stew",
      "modId": "farmersdelight",
      "type": "farmersdelight:cooking",
      "resultItem": "farmersdelight:fish_stew",
      "resultCount": 1,
      "ingredients": [
        { "kind": "item", "value": "minecraft:cod", "count": 1 }
      ],
      "rawJson": "{...}"
    }
  ]
}
```
Note: `tagNamespace` is `"forge"` for 1.20.1 Forge and `"c"` for 1.21.1 NeoForge.

## Gap Detectors (`dev.lasu.matchpatch.core.analyze`)

### `AuditReport`
```json
{
  "mcVersion": "1.20.1",
  "loader": "forge",
  "tagNamespace": "forge",
  "summary": {
    "modsScanned": 42,
    "itemsScanned": 3200,
    "recipesScanned": 1850,
    "untaggedCount": 24,
    "hardcodedRecipeCount": 19,
    "duplicateGroupCount": 7,
    "woodGapCount": 12,
    "healthScore": 74
  },
  "untaggedLookalikes": [
    {
      "id": "untagged:aquaculture:atlantic_cod->forge:raw_fishes",
      "itemId": "aquaculture:atlantic_cod",
      "modId": "aquaculture",
      "displayName": "Atlantic Cod",
      "category": "raw_fish",
      "suggestedTag": "forge:raw_fishes",
      "confidence": 0.95,
      "reason": "Edible item matching fish naming pattern; in #minecraft:fishes but missing #forge:raw_fishes",
      "existingTags": ["minecraft:fishes"],
      "isFood": true,
      "nutrition": 2
    }
  ],
  "hardcodedRecipes": [
    {
      "id": "hardcoded:farmersdelight:cooking/fish_stew:minecraft:cod",
      "recipeId": "farmersdelight:cooking/fish_stew",
      "modId": "farmersdelight",
      "recipeType": "farmersdelight:cooking",
      "resultItem": "farmersdelight:fish_stew",
      "resultCount": 1,
      "hardcodedItem": "minecraft:cod",
      "suggestedTag": "forge:raw_fishes",
      "category": "raw_fish",
      "confidence": 0.92,
      "reason": "Recipe hardcodes vanilla item minecraft:cod while 14 modded items belong to raw_fish"
    }
  ],
  "duplicateGroups": [
    {
      "id": "dup:flour",
      "normalizedName": "flour",
      "suggestedTag": "forge:flour",
      "items": [
        { "id": "create:wheat_flour", "modId": "create", "displayName": "Wheat Flour" },
        { "id": "bakery:flour", "modId": "bakery", "displayName": "Flour" }
      ],
      "sharedTags": []
    }
  ],
  "woodMatrix": {
    "woodSets": [
      { "woodId": "biomesoplenty:mahogany", "modId": "biomesoplenty", "name": "Mahogany", "plankId": "biomesoplenty:mahogany_planks" }
    ],
    "decorMods": [
      { "modId": "mcw_furniture", "name": "Macaw's Furniture" }
    ],
    "coverage": {
      "biomesoplenty:mahogany": {
        "mcw_furniture": 0
      }
    }
  }
}
```

## Patch Plan (`dev.lasu.matchpatch.core.export.PatchPlan`)
```json
{
  "mcVersion": "1.20.1",
  "loader": "forge",
  "packName": "matchpatch_generated",
  "tagAdditions": [
    { "tag": "forge:raw_fishes", "items": ["aquaculture:atlantic_cod", "tide:trout"] }
  ],
  "recipeRewrites": [
    {
      "recipeId": "farmersdelight:cooking/fish_stew",
      "fromItem": "minecraft:cod",
      "toTag": "forge:raw_fishes",
      "outputCountOverride": null
    }
  ],
  "customConversions": [
    {
      "id": "matchpatch:fillet_big_fish",
      "inputItem": "aquaculture:muskellunge",
      "outputItem": "farmersdelight:cod_slice",
      "outputCount": 4
    }
  ]
}
```

## HTTP API (`CompatHttpServer`)
- `GET /` and `GET /assets/*` — Serves static Web UI from classpath `assets/matchpatch/web/`
- `GET /api/health` returns the Minecraft version, loader, apply capability, KubeJS installation status, and available targets.
- `GET /api/snapshot` and `GET /api/audit` return the latest live registry snapshot and audit, including scan warnings.
- `GET /api/state` returns the saved plan, active target, format, Undo availability, and apply capabilities.
- `POST /api/preview/datapack` and `POST /api/preview/kubejs` accept a `PatchPlan` and return a `files` map and export warnings. KubeJS output can contain a server script and full recipe JSON files.
- `POST /api/apply` accepts `{ "format": "datapack" | "kubejs", "target": "...", "plan": PatchPlan }`. Apply replaces the saved plan. The browser starts edits from that plan, and sending an empty plan removes its generated files.
- `POST /api/undo` restores the previous plan and target. `POST /api/reset` removes managed files and clears Undo history.
- Mutations reload the server, refresh the snapshot and audit, and return verification counts for tag additions, removals, rewrites, and conversions. The instance stores the active plan, previous plan, and file manifest in `.matchpatch/state.json`.
