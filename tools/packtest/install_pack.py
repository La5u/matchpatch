#!/usr/bin/env python3
"""Install a Modrinth modpack (or a plain list of Modrinth projects) as a dedicated server for the Match & Patch self-test.

  install_pack.py mrpack <slug> <mc> <loader> <dir>        newest pack version for that game version and loader
  install_pack.py mods <listfile> <mc> <loader> <dir>      one Modrinth project slug per line, required deps added

Then installs the loader server, writes eula.txt and server.properties. Stdlib only. Downloads are cached in
~/.cache/packtest. Safe to rerun: finished downloads are kept.
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import urllib.parse
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

API = "https://api.modrinth.com/v2"
UA = "matchpatch-packtest/0.1"
CACHE = Path.home() / ".cache" / "packtest"
JAVA = {"1.20.1": Path.home() / ".local/jdks/jdk-17", "1.21.1": Path.home() / ".local/jdks/jdk-21"}


def get(url, data=None):
    req = urllib.request.Request(url, data=data, headers={"User-Agent": UA, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as response:
        return response.read()


def api(path, **params):
    query = "?" + urllib.parse.urlencode({k: json.dumps(v) if isinstance(v, list) else v
                                          for k, v in params.items()}) if params else ""
    return json.loads(get(API + path + query))


def download(url, target, sha1=None):
    target = Path(target)
    if target.exists() and (sha1 is None or hashlib.sha1(target.read_bytes()).hexdigest() == sha1):
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".part")
    tmp.write_bytes(get(url))
    if sha1 and hashlib.sha1(tmp.read_bytes()).hexdigest() != sha1:
        tmp.unlink()
        raise RuntimeError(f"hash mismatch for {url}")
    tmp.replace(target)
    return target


def cached(url, sha1):
    name = sha1 + "-" + urllib.parse.unquote(url.rsplit("/", 1)[-1])
    return download(url, CACHE / "files" / name, sha1)


def loader_versions(mc, loader):
    if loader == "forge":
        promos = json.loads(get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"))
        return promos["promos"].get(f"{mc}-recommended") or promos["promos"][f"{mc}-latest"]
    if loader == "neoforge":
        data = get("https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml").decode()
        prefix = mc.split(".", 1)[1] + "."
        versions = [v.split("</version>")[0] for v in data.split("<version>")[1:]]
        stable = [v for v in versions if v.startswith(prefix) and "beta" not in v]
        return stable[-1]
    if loader == "fabric":
        return json.loads(get("https://meta.fabricmc.net/v2/versions/loader"))[0]["version"]
    raise ValueError(loader)


def install_loader(mc, loader, version, server):
    java = str(JAVA[mc] / "bin" / "java")
    if loader == "fabric":
        installer = json.loads(get("https://meta.fabricmc.net/v2/versions/installer"))[0]["version"]
        url = f"https://meta.fabricmc.net/v2/versions/loader/{mc}/{version}/{installer}/server/jar"
        shutil.copy(download(url, CACHE / f"fabric-server-{mc}-{version}-{installer}.jar"), server / "server.jar")
        return
    if loader == "forge":
        full = f"{mc}-{version}"
        url = f"https://maven.minecraftforge.net/net/minecraftforge/forge/{full}/forge-{full}-installer.jar"
    else:
        url = f"https://maven.neoforged.net/releases/net/neoforged/neoforge/{version}/neoforge-{version}-installer.jar"
    jar = download(url, CACHE / url.rsplit("/", 1)[-1])
    if not (server / "run.sh").exists():
        subprocess.run([java, "-jar", str(jar), "--installServer"], cwd=server, check=True,
                       stdout=subprocess.DEVNULL)


def from_mrpack(slug, mc, loader, server):
    versions = api(f"/project/{slug}/version", game_versions=[mc], loaders=[loader])
    if not versions:
        raise SystemExit(f"{slug} has no {loader} {mc} version")
    version = versions[0]
    file = next(f for f in version["files"] if f["primary"]) if any(f["primary"] for f in version["files"]) \
        else version["files"][0]
    pack = cached(file["url"], file["hashes"]["sha1"])
    with zipfile.ZipFile(pack) as archive:
        index = json.loads(archive.read("modrinth.index.json"))
        for prefix in ("overrides/", "server-overrides/"):
            for name in archive.namelist():
                if name.startswith(prefix) and not name.endswith("/"):
                    target = server / name[len(prefix):]
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(archive.read(name))
    # Some packs mark client tools as server-safe; these open windows or refuse to start headless.
    client_only = ("missingmodschecker",)
    files = [f for f in index["files"] if f.get("env", {}).get("server") != "unsupported"
             and not any(name in f["path"].lower() for name in client_only)]
    deps = index["dependencies"]
    loader_version = deps.get("forge") or deps.get("neoforge") or deps.get("fabric-loader")

    def fetch(entry):
        source = cached(entry["downloads"][0], entry["hashes"]["sha1"])
        target = server / entry["path"]
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(source, target)

    with ThreadPoolExecutor(8) as pool:
        list(pool.map(fetch, files))
    print(f"{slug} {version['version_number']}: {len(files)} server files, {loader} {loader_version}")
    return loader_version


def from_list(listfile, mc, loader, server):
    wanted = [line.split("#")[0].strip() for line in Path(listfile).read_text().splitlines()]
    wanted = [slug for slug in wanted if slug]
    chosen, queue, skipped = {}, list(wanted), []
    while queue:
        slug = queue.pop(0)
        if slug in chosen:
            continue
        try:
            versions = api(f"/project/{slug}/version", game_versions=[mc], loaders=[loader])
        except Exception as error:  # noqa: BLE001 - report and move on
            skipped.append(f"{slug}: {error}")
            continue
        if not versions:
            skipped.append(f"{slug}: no {loader} {mc} version")
            continue
        version = versions[0]
        chosen[slug] = version
        for dep in version["dependencies"]:
            if dep["dependency_type"] == "required" and dep.get("project_id"):
                queue.append(dep["project_id"])
    mods = server / "mods"
    mods.mkdir(parents=True, exist_ok=True)

    def fetch(version):
        file = next((f for f in version["files"] if f["primary"]), version["files"][0])
        shutil.copy(cached(file["url"], file["hashes"]["sha1"]), mods / file["filename"])

    with ThreadPoolExecutor(8) as pool:
        list(pool.map(fetch, chosen.values()))
    (server / "packtest-skipped.txt").write_text("\n".join(skipped) + "\n")
    print(f"{len(chosen)} mods installed, {len(skipped)} skipped")
    return None


def main():
    kind, source, mc, loader, server = sys.argv[1:6]
    server = Path(server).resolve()
    server.mkdir(parents=True, exist_ok=True)
    version = from_mrpack(source, mc, loader, server) if kind == "mrpack" else from_list(source, mc, loader, server)
    version = version or loader_versions(mc, loader)
    install_loader(mc, loader, version, server)
    (server / "eula.txt").write_text("eula=true\n")
    props = server / "server.properties"
    if not props.exists():
        props.write_text("online-mode=false\nlevel-type=minecraft\\:flat\ngenerate-structures=false\n"
                         "spawn-protection=0\nmax-tick-time=-1\nsync-chunk-writes=false\nview-distance=4\n"
                         "simulation-distance=4\n")
    (server / "packtest.json").write_text(json.dumps({"mc": mc, "loader": loader, "loaderVersion": version}))
    print("installed", server)


if __name__ == "__main__":
    main()
