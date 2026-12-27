# Match & Patch architecture

Match & Patch is a native Minecraft workbench for Forge 1.20.1, NeoForge 1.21.1, and Fabric 1.20.1 and 1.21.1. The `matchpatch` command opens it for operators.

- `core/` is the Java 17 library. It describes registries with `RegistrySnapshot`, produces `AuditReport`, stages edits as a `PatchPlan`, and generates datapack or KubeJS files. `MatchPatchController` owns the workbench state and uses `UiHost` for rendering, input, and server actions.
- The four workbench modules extract live items, fluids, tags and recipes. They provide the native screen, transport the workbench payloads and run server reloads. Minecraft 1.21.1 builds use Java 21. The separate Fabric 26.2 module runs read-only commands on Java 25.
- `tools/packtest/` runs the headless workbench against modpack servers. Each attempt retains its verdict, process exit, log, and mod list.

## Machine recipes

`RegistrySnapshot` keeps the item registry and the `FluidCatalog` separate. The catalog maps fluid IDs to optional bucket icons and fluid tags to resolved members. Old snapshots have an unavailable catalog, so they can preview recipe evidence without offering fluid edits.

`RecipeJsonIngredients` visits item selectors on recognized input paths. `MachineItems` locates named selectors within wrappers so a slot edit preserves the quantity. `RecipeConditions` resolves the active branch of Forge conditional recipes. `RecipeFluids` reads Create arrays and delegates named machine positions to `MachineFluidFields`. Positions refer to JSON array indexes or explicit machine slots. Unknown positions, constraints and unsupported formats are read-only.

The workbench sends each fluid change as its own `PatchPlan.FluidEdit`, identified by recipe, direction and slot. The original selector and amount guard against stale drafts. `FluidEditor` checks the source, loader format, amount and live registry before editing. Datapacks and KubeJS use the same rewritten JSON for these recipes. This keeps changes scoped to the intended field even when an item and a fluid share an ID.

Create collision checks compare simple recipes with the same machine, heat requirement and input count. They look for overlapping inputs with matching quantities, including tag members, then compare the results and byproducts. Unknown predicates and chance outputs are outside this check. A clean report cannot establish that all custom machine logic is compatible.

## Apply and Undo

Apply scans the live registries and compares the staged plan against existing recipe collisions. New overlaps require confirmation. The shared applier writes generated files, reloads the server, and verifies the live tag and recipe changes before committing the new revision. A failed reload or verification restores the previous files and leaves the submitted draft available.

For fluids, verification requires a loaded recipe of the expected type, a registered selector and the expected slot, direction and amount in the active recipe resource after reload. Scripts can change machine behavior independently of that resource. The Create Fabric client test also inspects the running mixer's fluid ingredients and results.

World datapacks keep their manifest and Undo revision in the world's `.matchpatch/state.json`. Global datapacks and KubeJS output use the instance's `.matchpatch/global-state.json`. The manifest tracks generated paths and original recipes so subsequent edits apply against the underlying recipe source. The generated datapack or KubeJS files can run independently.

Companion edits change Every Compat and Almost Unified configuration files and may require a restart. **Undo** restores the previous pack revision. **Undo config changes** restores the last companion configuration backup. **Reset All** clears the current pack and restores the companion backup. Use **Save** for drafts and the Draft tab for portable project files.
