"""Inspect the built frontend notices and inventory nested JVM dependencies."""
import hashlib
import io
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
repo = Path.home() / ".m2/repository"


def java_license(pom: Path) -> str:
    model = ET.parse(pom).getroot()
    declared = [item.findtext("{*}name") for item in model.findall("./{*}licenses/{*}license")]
    if declared:
        return ", ".join(declared)
    parent = model.find("{*}parent")
    if parent is None:
        raise ValueError(f"Missing license in {pom.name}")
    group, name, version = [parent.findtext("{*}" + k) for k in ("groupId", "artifactId", "version")]
    return java_license(repo / group.replace(".", "/") / name / version / f"{name}-{version}.pom")


def resolve_pom(jar: Path) -> Path:
    pom = jar.with_suffix(".pom")
    if pom.exists():
        return pom
    # Classifier artifacts (e.g. netty-*-osx-aarch_64.jar) share the base artifact POM.
    version_dir = jar.parent
    artifact_dir = version_dir.parent
    base = version_dir / f"{artifact_dir.name}-{version_dir.name}.pom"
    if base.exists():
        return base
    return pom


def inventory(jar: Path, destination: Path) -> None:
    rows = []
    cache = {p.name: p for p in repo.rglob("*.jar")}
    with ZipFile(jar) as z:
        for path in sorted(z.namelist()):
            if not path.startswith("BOOT-INF/lib/") or not path.endswith(".jar"):
                continue
            data = z.read(path)
            name = Path(path).name
            if name.startswith("spring-boot-jarmode-tools-"):
                license_name = "Apache-2.0"
            else:
                local = cache.get(name)
                if local is None:
                    raise ValueError("Artifact not found in local Maven repository: " + name)
                if data != local.read_bytes():
                    raise ValueError("Artifact hash mismatch: " + name)
                license_name = java_license(resolve_pom(local))
            with ZipFile(io.BytesIO(data)) as nested:
                notices = [n for n in nested.namelist()
                           if Path(n).name.upper().startswith(("LICENSE", "NOTICE", "COPYING"))]
            rows.append(dict(file=name, license=license_name,
                             sha256=hashlib.sha256(data).hexdigest(), notices=notices))
        web_notices = z.read("BOOT-INF/classes/static/THIRD-PARTY.txt")
    destination.write_text(json.dumps(rows, indent=2, ensure_ascii=False) + "\n")
    destination.with_name("THIRD-PARTY.txt").write_bytes(web_notices)
    print("JVM dependencies:", len(rows))


if __name__ == "__main__":
    if len(sys.argv) == 1:
        web_notices = root / "web" / "dist" / "THIRD-PARTY.txt"
        if not web_notices.exists():
            raise SystemExit("Build the web console first: web/dist/THIRD-PARTY.txt is missing")
        print("Frontend notices:", web_notices, web_notices.stat().st_size, "bytes")
    elif len(sys.argv) == 3:
        inventory(Path(sys.argv[1]), Path(sys.argv[2]))
    else:
        raise SystemExit("Usage: deploy/notices.py [jar dependencies.json]")
