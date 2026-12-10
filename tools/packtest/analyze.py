#!/usr/bin/env python3
"""analyze.py <out dir>: summarize selftest/snapshot.json + audit.json into analysis.md for human review.

Checks what the in-game audit should catch:
  - duplicate ores/ingots/nuggets/dusts per material across mods, and whether the audit reported them
  - items that no recipe produces, per mod (Every Compat generated blocks with no recipe are broken crafts)
  - per-detector finding counts with samples
"""
import collections
import json
import re
import sys
from pathlib import Path

out = Path(sys.argv[1])
snap = json.loads((out / "selftest" / "snapshot.json").read_text())
audit = json.loads((out / "selftest" / "audit.json").read_text())
report = json.loads((out / "selftest" / "report.json").read_text())
lines = [f"# {out.name}", ""]

lines.append("## Self-test steps")
for step in report["steps"]:
    lines.append(f"- {'OK ' if step['ok'] else 'FAIL'} **{step['name']}** ({step['millis']} ms): {step['message'][:500]}")
    lines += [f"    - {d[:300]}" for d in step["details"][:10]]
lines.append("")

items = {item["id"]: item for item in snap["items"]}
produced = collections.Counter(recipe["resultItem"] for recipe in snap["recipes"])
used = collections.Counter(ing["value"] for recipe in snap["recipes"] for ing in recipe["ingredients"]
                           if ing["kind"] == "item")

# Duplicate materials: <material>_<form> or <form>_<material> from several namespaces.
FORMS = ["ore", "deepslate_ore", "raw", "ingot", "nugget", "dust", "plate", "gear", "rod", "block"]
groups = collections.defaultdict(set)
for item_id in items:
    namespace, path = item_id.split(":", 1)
    for form in FORMS:
        match = re.fullmatch(rf"(?:raw_)?([a-z]+)_{form}" if form != "raw" else r"raw_([a-z]+)", path)
        if match and match.group(1) not in {"deepslate", "nether", "end", "stone", "storage", "dark", "light"}:
            groups[(match.group(1), form)].add(item_id)
dupes = {key: ids for key, ids in groups.items() if len({i.split(":")[0] for i in ids}) > 1}
reported = set()
for group in audit.get("duplicateGroups", []):
    for item in group.get("items", []):
        reported.add(item.get("id") or item.get("itemId"))
lines.append(f"## Duplicate materials across mods ({len(dupes)})")
for (material, form), ids in sorted(dupes.items()):
    missed = [i for i in ids if i not in reported]
    tag = "reported" if not missed else f"NOT reported: {', '.join(sorted(missed))}"
    lines.append(f"- {material} {form}: {', '.join(sorted(ids))} -> {tag}")
lines.append("")

# Uncraftable items per mod. Natural blocks and drops are expected; decor variants are not.
by_mod = collections.defaultdict(list)
for item_id, item in items.items():
    if produced[item_id] == 0:
        by_mod[item_id.split(":")[0]].append(item_id)
lines.append("## Items no recipe produces (per mod; decor/compat mods should be near 0)")
for mod, ids in sorted(by_mod.items(), key=lambda kv: -len(kv[1]))[:40]:
    share = len(ids) / max(1, sum(1 for i in items if i.startswith(mod + ":")))
    lines.append(f"- {mod}: {len(ids)} ({share:.0%}) e.g. {', '.join(sorted(ids)[:6])}")
compat = sorted(i for i in by_mod.get("everycomp", []))
lines.append(f"\nEvery Compat items with no recipe: {len(compat)} of "
             f"{sum(1 for i in items if i.startswith('everycomp:'))}: {', '.join(compat[:30])}")
lines.append("")

lines.append("## Audit findings")
for key, value in audit.items():
    if isinstance(value, list):
        lines.append(f"### {key}: {len(value)}")
        for entry in value[:15]:
            lines.append("- " + json.dumps(entry, ensure_ascii=False)[:400])
lines.append("")
lines.append(f"Summary: {json.dumps(audit.get('summary'))}")
(out / "analysis.md").write_text("\n".join(lines) + "\n")
print(out / "analysis.md")
