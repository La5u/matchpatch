# Pack test status (2026-12-09)
- Harness: -Dmatchpatch.selftest=<dir> (all 4 loaders) drives the real UI controller headless; tools here install/run/prune/analyze on `ssh server` ~/packtest.
- bmc4 (Modrinth Better MC 4): dropped; needs CurseForge-only Sinytra Connector, crashes headless.
- niche-forge-1.20.1 (264 mods): stopped 2026-12-09 for server reboot; rerun `tools/run_pack.sh packs/niche-forge-1.20.1 matchpatch-forge-1.20.1-0.1.0.jar out/niche-forge-1.20.1 5G` (prune now handles crash reports)
- niche-neoforge-1.21.1 (296), niche-fabric-1.20.1 (272), niche-fabric-1.21.1: installed/installing, queued

## Astra audit · 2026-12-10 — next packtest handoff

- **Fix false greens before trusting the loader matrix.** `SelfTest.run` writes `report.json` even after an aborted test and exposes the verdict in its top-level boolean `ok`. `run_pack.sh:6` currently exits 0 merely if the file exists; `run_selftest.sh` records the JVM exit in `exit.txt` but returns the final `cat` status. Require a clean process exit **and** valid JSON with `ok == true`; a completed negative report should fail without pruning or retrying. Verify with tiny true/false/malformed/timeout fixtures before another large pack run.
- **Keep failed-attempt evidence.** Each retry passes the same output path to `run_selftest.sh`, which clears it before launching. Use a fresh attempt subdirectory, retaining the exit code, logs, report and exact pruned JAR list; point the final summary at the winning/last attempt. Check a two-attempt fixture keeps both logs. No live pack runs or edits to the harness were made for this audit.
