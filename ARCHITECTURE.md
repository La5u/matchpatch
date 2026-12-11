# Match & Patch architecture

Match & Patch is a native Minecraft workbench for Forge 1.20.1, NeoForge 1.21.1, and Fabric 1.20.1 and 1.21.1. The `matchpatch` command opens it for operators.

- `core/` is the Java 17 library. It describes registries with `RegistrySnapshot`, produces `AuditReport`, stages edits as a `PatchPlan`, and generates datapack or KubeJS files. `MatchPatchController` owns the workbench state and uses `UiHost` for rendering, input, and server actions.
- The four loader modules extract live items, tags, and recipes. They provide the native screen, transport the workbench payloads, and run server reloads. Minecraft 1.21.1 builds use Java 21.
- `tools/packtest/` runs the headless workbench against modpack servers. Each attempt retains its verdict, process exit, log, and mod list.

## Apply and Undo

Apply scans the live registries and compares the staged plan against existing recipe collisions. New overlaps require confirmation. The shared applier writes generated files, reloads the server, and verifies the live tag and recipe changes before committing the new revision. A failed reload or verification restores the previous files and leaves the submitted draft available.

World datapacks keep their manifest and Undo revision in the world's `.matchpatch/state.json`. Global datapacks and KubeJS output use the instance's `.matchpatch/global-state.json`. The manifest tracks generated paths and original recipes so subsequent edits apply against the underlying recipe source. The generated datapack or KubeJS files can run independently.

Companion edits change Every Compat and Almost Unified configuration files and may require a restart. **Undo** restores the previous pack revision. **Undo config changes** restores the last companion configuration backup. **Reset All** clears the current pack and restores the companion backup. Use **Save** for drafts and the Draft tab for portable project files.
