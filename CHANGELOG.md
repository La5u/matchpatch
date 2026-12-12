# Changelog

## Unreleased

- Added a searchable Diagnose tab for ingredient checks, nested tags, recipe pack order, scanner gaps and local loader errors.
- Added dependency traces, missing source reports, namespace comparisons and saved-draft simulation.

- Added Draft review, recipe impact counts, confidence explanations, world-specific drafts and persistent ignore rules.
- Added operator commands for Markdown reports, pack update comparisons and datapack destination selection.
- Verified shapeless rewrites against original ingredients and rejected conversions with extra inputs.
- Made companion config edits transactional and protected external changes during Undo.
- Fixed a collision scan crash when recipes have dynamic outputs.

## 0.1.0
- Initial release for Forge 1.20.1, NeoForge 1.21.1, Fabric 1.20.1 and Fabric 1.21.1.
- `/matchpatch` in-game workbench: untagged lookalike items, hardcoded recipe inputs with manual recipe editing, cross-mod duplicates and recipe collisions, Every Compat wood/decor coverage.
- Almost Unified and Every Compat config editing with backup and Undo.
- Drafts, shareable `.matchpatch.json` projects, Datapack or KubeJS export.
