import os
import json
import struct
import logging
from pathlib import Path

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s"
)
log = logging.getLogger(__name__)

# Répertoire contenant les fichiers à vérifier
FILES_DIR      = "/chemin/vers/fichiers"
REGISTRY_PATH  = "/var/lib/filebeat/registry/filebeat/active.dat"


def get_file_sizes(directory: str) -> dict:
    """Retourne { filepath: size } pour tous les fichiers du répertoire."""
    sizes = {}
    for path in Path(directory).rglob("*"):
        if path.is_file():
            sizes[str(path)] = path.stat().st_size
    return sizes


def parse_registry(registry_path: str) -> dict:
    """
    Parse le registre Filebeat filestream.
    Retourne { source_path: offset }
    """
    offsets = {}
    try:
        with open(registry_path, "r") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    entry = json.loads(line)
                    source = entry.get("v", {}).get("meta", {}).get("source")
                    offset = entry.get("v", {}).get("cursor", {}).get("offset")
                    if source and offset is not None:
                        offsets[source] = offset
                except json.JSONDecodeError:
                    continue
    except FileNotFoundError:
        log.error(f"Registry not found: {registry_path}")
    return offsets


def check_completeness(files_dir: str, registry_path: str):
    file_sizes = get_file_sizes(files_dir)
    registry   = parse_registry(registry_path)

    fully_read    = []
    partially_read = []
    not_started   = []

    for filepath, size in file_sizes.items():
        offset = registry.get(filepath)

        if offset is None:
            not_started.append({
                "file"   : filepath,
                "size"   : size,
                "offset" : 0,
                "missing": size
            })
        elif offset < size:
            partially_read.append({
                "file"   : filepath,
                "size"   : size,
                "offset" : offset,
                "missing": size - offset,
                "pct"    : f"{offset/size*100:.1f}%"
            })
        else:
            fully_read.append(filepath)

    # ── Report ──
    log.info(f"Total files      : {len(file_sizes)}")
    log.info(f"Fully read       : {len(fully_read)} ✅")
    log.info(f"Partially read   : {len(partially_read)} ⚠️")
    log.info(f"Not started      : {len(not_started)} ❌")

    if partially_read:
        log.warning("── Partially read files ──")
        for f in partially_read:
            log.warning(
                f"  {f['file']} | "
                f"read {f['pct']} | "
                f"missing {f['missing']} bytes"
            )

    if not_started:
        log.error("── Files not started ──")
        for f in not_started:
            log.error(f"  {f['file']} | size: {f['size']} bytes")

    return {
        "fully_read"    : fully_read,
        "partially_read": partially_read,
        "not_started"   : not_started
    }


if __name__ == "__main__":
    check_completeness(FILES_DIR, REGISTRY_PATH)
