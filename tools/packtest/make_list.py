#!/usr/bin/env python3
"""make_list.py <mc> <loader> <count> <out file>: pick content mods for a stress pack from Modrinth.

Takes mods that add items and recipes (food, decoration, worldgen, equipment, technology, magic, mobs, storage),
skipping the most popular ones to reach niche mods, and always includes the companion mods Match & Patch integrates
with. Server-unsupported and library-only projects are skipped.
"""
import json
import sys
import urllib.parse
import urllib.request

API = "https://api.modrinth.com/v2/search"
CATEGORIES = ["food", "decoration", "worldgen", "equipment", "technology", "magic", "mobs", "storage", "adventure"]
COMPANIONS = {
    "forge": ["every-compat", "almost-unified", "kubejs", "macaws-furniture", "biomes-o-plenty", "farmers-delight",
              "another-furniture", "aquaculture", "create"],
    "neoforge": ["every-compat", "almost-unified", "kubejs", "macaws-furniture", "biomes-o-plenty", "farmers-delight",
                 "another-furniture", "create"],
    "fabric": ["fabric-api", "every-compat", "almost-unified", "kubejs", "macaws-furniture", "farmers-delight-refabricated",
               "another-furniture", "create-fabric"],
}
SKIP = {"jei", "rei", "emi", "jade", "waystones", "journeymap", "xaeros-minimap", "xaeros-world-map", "sodium",
        "iris", "embeddium", "oculus", "entityculling", "modernfix", "ferrite-core", "lithium", "c2me-fabric"}


def search(mc, loader, category, offset):
    facets = [["project_type:mod"], [f"categories:{loader}"], [f"versions:{mc}"], [f"categories:{category}"],
              ["server_side:required", "server_side:optional"]]
    query = urllib.parse.urlencode({"facets": json.dumps(facets), "index": "downloads", "limit": 100,
                                    "offset": offset})
    req = urllib.request.Request(f"{API}?{query}", headers={"User-Agent": "matchpatch-packtest/0.1"})
    return json.loads(urllib.request.urlopen(req, timeout=60).read())["hits"]


def main():
    mc, loader, count, out = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
    picked = list(COMPANIONS[loader])
    per_category = max(1, count // len(CATEGORIES))
    for category in CATEGORIES:
        # Ranks 30-330, evenly spaced: popular enough to work, rare enough to be untested together.
        hits = [hit for offset in (30, 130, 230) for hit in search(mc, loader, category, offset)]
        hits = [hit for hit in hits if hit["slug"] not in SKIP and "library" not in hit["categories"]]
        step = max(1, len(hits) // per_category)
        for hit in hits[::step][:per_category]:
            if hit["slug"] not in picked:
                picked.append(hit["slug"])
    with open(out, "w") as handle:
        handle.write("\n".join(picked) + "\n")
    print(len(picked), "mods ->", out)


if __name__ == "__main__":
    main()
