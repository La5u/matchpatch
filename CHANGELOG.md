# Changelog

## Unreleased

- Added a read-only, command-only **Fabric 26.2** alpha (`fabric-26.2`, `0.1.0-alpha.1`, Java 25, Fabric Loader `>=0.20.1`, Fabric API) with operator-only `/mp` / `/matchpatch` diagnostics (`status`/`scan`, `diagnose`, `trace`, `sources`, `matrix`, `conflicts`), automatic cache invalidation on successful datapack reload, and chat-length capping (no GUI workbench or disk/datapack writes yet).

## 0.1.4

- **Recipes** groups changes under headings like “Oak Planks → any planks (16 recipes)”. The recipes sit underneath, and hovering the heading shows the full tag ID.
- Edit fluid inputs, tags, outputs and amounts in supported Create, Mekanism and PneumaticCraft recipes. **Draft → Review** shows amounts in mB or Fabric droplets. Constrained fluid stacks stay read-only.
- **Diagnose** lists fluid producers, consumers and tag members. Exact IDs rank ahead of similarly named tags. Searching by another ingredient's name finds the recipe without selecting an unrelated fix.
- Item swaps preserve same-named fluids, machine input quantities, conditions and byproducts. Machines that report no fixed item output can show a read-only JSON preview.
- **Conflicts** checks simple Create recipes for matching inputs and different results. Apply checks fluid fields again after reload and rolls back if they do not match.
- `/mp simulate` follows fluid outputs into downstream recipes, including through fluid tags. It warns if a change removes the last visible recipe for a fluid.
- Added mod JAR checks and disposable server tests with a scripted item, a bucketless fluid sharing its ID, custom recipes and competing mixer outputs.

## 0.1.3

- Fixed **Undo** refusing to go back past an Apply that removed every fix. It said the patch belonged to another world.
- **Export** no longer replaces a project with the same name. It adds a number instead.
- Draft and report files are no longer written through a linked `.matchpatch` folder, which could change another world.
- **Reset All** now asks on the button itself, and any edit cancels it.
- In Draft, only the x removes a row.
- In Conflicts, **Drop** is off while the search hides the selected recipe.
- Review tooltips list recipes by mod instead of repeating the mod ID on every line.

## 0.1.2

- Lists show names instead of long IDs. The mod is named once per heading, and hovering a row still shows the full ID.
- Review shows one row per replacement, with the recipes it changes, instead of one row per recipe.
- Diagnose no longer repeats the ID of the selected row, and Draft hides its recipe count when it is zero.
- Shorter explanations next to recipe suggestions.
- The Fabric files now only load on the Minecraft version they were built for.

## 0.1.1

- Recipes that share a suggested replacement now sit under one heading with a checkbox for the whole group.
- The confidence score only appears below 85%.
- Review shows one row per tag and one for recipe slots that change the same way. Hover a tag to see the items.
- Conflicts puts all recipes that fight over the same input under one heading. You can now disable any number of them as long as one stays, and **Drop** covers every rival mod in the group.
- Far less text: tooltips no longer repeat what the screen already shows. Readable labels in Diagnose.
- Changes are refused when the patch, draft, destination or companion settings changed after the screen was opened, so one operator's old screen cannot silently replace another's work. Update both the server and the client for this.
- **Ctrl+Z** and **Ctrl+Y** undo and redo edits in the menu, up to 500 steps, including across Apply, Clear Draft and Reset.
- **Ctrl+F** searches, **Ctrl+S** saves the draft and **Ctrl+C** copies the ID under the mouse. Right-click a search box to clear it.
- Shift+click selects a range, the arrow keys and Enter work in the main list of every tab except Draft, and Items and Recipes can be sorted by name or mod.
- The menu reopens on the tab you used last.
- Added a key binding that opens the menu. It has no key until you set one in Controls.
- **Undo** now goes back through the last 100 Applies instead of one, even after a restart.
- Apply, Undo and Reset keep a copy of generated files you edited by hand, in the world's `.matchpatch/edited/`.
- Undoing companion configs keeps your staged settings.
- Opening a draft that was saved for a different patch now shows a warning.
- Fixed "not saved" staying on after a partly failed Apply, and Clear Draft staying off after saving an empty draft.
- Fixed Apply failing when the launcher passes a symlinked game folder.

## 0.1.0

- Initial release for Forge 1.20.1, NeoForge 1.21.1, Fabric 1.20.1 and Fabric 1.21.1.
- `/matchpatch` in-game workbench: untagged lookalike items, hardcoded recipe inputs with manual recipe editing, cross-mod duplicates and recipe collisions, Every Compat wood/decor coverage.
- Almost Unified and Every Compat config editing with backup and Undo.
- Drafts, shareable `.matchpatch.json` projects, Datapack or KubeJS export.
- Added a searchable Diagnose tab for ingredient checks, nested tags, recipe pack order, scanner gaps and local loader errors.
- Added dependency traces, missing source reports, namespace comparisons and saved-draft simulation.
- Added Draft review, recipe impact counts, confidence explanations, world-specific drafts and persistent ignore rules.
- Added operator commands for Markdown reports, pack update comparisons and datapack destination selection.
- Verified shapeless rewrites against original ingredients and rejected conversions with extra inputs.
- Made companion config edits transactional and protected external changes during Undo.
- Fixed a collision scan crash when recipes have dynamic outputs.
