#!/usr/bin/env python3
"""prune_missing.py <server dir> [attempt dir]: move mods whose dependencies are missing (per logs/latest.log) to mods-pruned/.

Packs on Modrinth often leave out CurseForge-only mods, so a few dependents cannot load. Prints how many jars moved;
exit 1 when nothing could be pruned. Handles Forge/NeoForge ("Mod X requires Y") and Fabric ("Mod 'X' (x) ... requires").
"""
import io
import json
import re
import shutil
import sys
import zipfile
from pathlib import Path

server = Path(sys.argv[1])
latest_log = server / "logs" / "latest.log"
log = latest_log.read_text(errors="replace") if latest_log.is_file() else ""
log = re.sub(r"(§|\?)[0-9a-fk-or]", "", log)  # strip colour codes, also when mangled to '?'

broken = set()
broken.update(re.findall(r"Mod (\S+) requires \S+ .*\n.*?not installed", log))
# Fabric: missing deps, wrong dep versions, wrong Java.
broken.update(re.findall(r"Mod '.*?' \(([^)\s]+)\) \S+ requires ", log))
# Mixins that break vanilla/other mods at load.
broken.update(re.findall(r"from mod (\S+) failed injection check", log))
broken.update(re.findall(r"Mixin apply for mod (\S+) failed", log))
# Crash reports name the jar of each mod that failed to construct (wrong Java, class errors).
bad_files = set()
for report in (server / "crash-reports").glob("*.txt"):
    text = report.read_text(errors="replace")
    bad_files.update(Path(f).name for f in re.findall(r"File (\S+\.jar) is a \w+ mod and cannot be loaded", text))
    broken.update(re.findall(r"\(([a-z0-9_]+)\) has failed to load correctly", text))
    bad_files.update(Path(f).name for f in re.findall(r"Mod File: (\S+\.jar)", text))
    # Runtime crashes (e.g. "Ticking entity" with NoSuchFieldError) inside a mixin handler: blame the mixin's mod.
    head = text.split("A detailed walkthrough", 1)[0]
    broken.update(set(re.findall(r"\$[a-z0-9]{6}\$([a-z0-9_]+)\$", head))
                  - {"matchpatch", "minecraft", "neoforge", "forge", "fabricloader"})
    report.unlink()
for name in bad_files:
    if (server / "mods" / name).exists():
        (server / "mods-pruned").mkdir(exist_ok=True)
        shutil.move(str(server / "mods" / name), server / "mods-pruned" / name)
        print("pruned crashed", name)
if bad_files and not broken:
    sys.exit(0)
# Broken data files that stop the server (e.g. an addon preset that needs a pruned mod): prune the shipping jar.
for ns, path in re.findall(r"Failed to parse ([a-z0-9_.-]+):(\S+?) from pack", log):
    entry = f"data/{ns}/{path}"
    for jar in sorted((server / "mods").glob("*.jar")):
        try:
            with zipfile.ZipFile(jar) as archive:
                if entry in archive.namelist():
                    bad_files.add(jar.name)
        except zipfile.BadZipFile:
            pass
for name in bad_files:
    if (server / "mods" / name).exists():
        (server / "mods-pruned").mkdir(exist_ok=True)
        shutil.move(str(server / "mods" / name), server / "mods-pruned" / name)
        print("pruned broken data", name)
if bad_files and not broken:
    sys.exit(0)
# Fallback: blame the mod jars / mixin owners in the last crash stack.
if not broken:
    console = Path(sys.argv[2]) / "console.log" if len(sys.argv) > 2 else latest_log
    tail = console.read_text(errors="replace")[-60000:] if console.exists() else log[-60000:]
    jars = {p.name for p in (server / "mods").glob("*.jar")}
    blamed = [j for j in dict.fromkeys(reversed(re.findall(r"~\[([^\]%!]+\.jar)", tail))) if j in jars]
    blamed_ids = set(re.findall(r"\$[a-z0-9]{6}\$([a-z0-9_]+)\$", tail))
    blamed_ids |= set(re.findall(r"from mod ([a-z0-9_]+)", tail[-20000:]))
    for name in blamed[:1]:
        (server / "mods-pruned").mkdir(exist_ok=True)
        shutil.move(str(server / "mods" / name), server / "mods-pruned" / name)
        print("pruned blamed", name)
        sys.exit(0)
    broken |= blamed_ids - {"matchpatch", "minecraft", "neoforge", "forge", "fabricloader"}
# Forge "Mod file ... needs language provider" / incompatible duplicates are left for a human.
if not broken:
    print("nothing to prune")
    sys.exit(1)


def mod_ids(jar, depth=0):
    """Mod IDs in a jar, including jar-in-jar mods (Forge jarjar, Fabric META-INF/jars)."""
    ids = set()
    try:
        with zipfile.ZipFile(jar) as archive:
            names = set(archive.namelist())
            for toml in ("META-INF/mods.toml", "META-INF/neoforge.mods.toml"):
                if toml in names:
                    ids.update(re.findall(r'modId\s*=\s*"([^"]+)"', archive.read(toml).decode(errors="replace")))
            if "fabric.mod.json" in names:
                ids.add(json.loads(archive.read("fabric.mod.json"), strict=False).get("id"))
            if depth < 2:
                for name in names:
                    if name.endswith(".jar") and name.startswith("META-INF/"):
                        ids |= mod_ids(io.BytesIO(archive.read(name)), depth + 1)
    except (zipfile.BadZipFile, ValueError, KeyError):
        pass
    return ids


pruned = server / "mods-pruned"
pruned.mkdir(exist_ok=True)
moved = 0
for jar in sorted((server / "mods").glob("*.jar")):
    hit = mod_ids(jar) & broken
    if hit:
        shutil.move(str(jar), pruned / jar.name)
        print("pruned", jar.name, sorted(hit))
        moved += 1
print(f"{moved} jars pruned for {sorted(broken)}")
sys.exit(0 if moved or bad_files else 1)
