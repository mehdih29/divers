import os
import json
import logging
from pathlib import Path

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s"
)
log = logging.getLogger(__name__)

FILES_DIR    = "/chemin/vers/fichiers"
REGISTRY_DIR = "/var/lib/filebeat/registry/filebeat"


# ── Registry parser ───────────────────────────────────────────────

def get_latest_snapshot(registry_dir: str) -> Path | None:
    """
    Retourne le snapshot N.json le plus récent.
    Exclut meta.json et log.json.
    """
    registry_path = Path(registry_dir)

    snapshots = [
        f for f in registry_path.glob("*.json")
        if f.name not in ("meta.json", "log.json")
        and f.stem.isdigit()
    ]

    if not snapshots:
        log.warning("No snapshot file found (no compaction yet)")
        return None

    # Le plus grand numéro = le plus récent
    latest = max(snapshots, key=lambda f: int(f.stem))
    log.info(f"Using snapshot: {latest.name}")
    return latest


def parse_snapshot(snapshot_path: Path) -> dict:
    """
    Parse le snapshot N.json.
    Retourne { source_path: offset }
    """
    offsets = {}

    if not snapshot_path:
        return offsets

    with open(snapshot_path, "r") as f:
        content = f.read().strip()
        if not content:
            return offsets

        try:
            # Le snapshot est un JSON array [ {k, v}, {k, v}, ... ]
            entries = json.loads(content)
            for entry in entries:
                source = entry.get("v", {}).get("meta", {}).get("source")
                offset = entry.get("v", {}).get("cursor", {}).get("offset")
                if source and offset is not None:
                    offsets[source] = offset
        except json.JSONDecodeError as e:
            log.error(f"Failed to parse snapshot: {e}")

    log.info(f"Snapshot loaded: {len(offsets)} entries")
    return offsets


def parse_wal(registry_dir: str, base_offsets: dict) -> dict:
    """
    Rejoue log.json par-dessus le snapshot.
    Met à jour / supprime les entrées selon les ops du WAL.
    Retourne l'état final { source_path: offset }
    """
    offsets   = base_offsets.copy()
    wal_path  = Path(registry_dir) / "log.json"

    if not wal_path.exists():
        log.warning("log.json not found — using snapshot only")
        return offsets

    wal_updates = 0

    with open(wal_path, "r") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                entry  = json.loads(line)
                op     = entry.get("op")
                source = entry.get("v", {}).get("meta", {}).get("source")
                offset = entry.get("v", {}).get("cursor", {}).get("offset")
                key    = entry.get("k", "")

                if op == "set" and source and offset is not None:
                    offsets[source] = offset
                    wal_updates += 1

                elif op == "remove" and source:
                    # Fichier supprimé du registre — clean_removed
                    offsets.pop(source, None)
                    wal_updates += 1

            except json.JSONDecodeError:
                continue

    log.info(f"WAL replayed: {wal_updates} updates applied")
    return offsets


def build_registry(registry_dir: str) -> dict:
    """
    État final du registre =
      snapshot N.json  (état compacté)
    + log.json         (updates récents non compactés)
    """
    snapshot_path = get_latest_snapshot(registry_dir)

    # 1. Charge le snapshot
    offsets = parse_snapshot(snapshot_path) if snapshot_path else {}

    # 2. Rejoue le WAL par-dessus
    offsets = parse_wal(registry_dir, offsets)

    return offsets


# ── File size helpers ─────────────────────────────────────────────

def get_file_sizes(directory: str) -> dict:
    """Retourne { filepath: size } pour tous les fichiers du répertoire."""
    sizes = {}
    for path in Path(directory).rglob("*"):
        if path.is_file():
            sizes[str(path)] = path.stat().st_size
    return sizes


# ── Completeness check ────────────────────────────────────────────

def check_completeness(files_dir: str, registry_dir: str):
    file_sizes = get_file_sizes(files_dir)
    registry   = build_registry(registry_dir)

    fully_read     = []
    partially_read = []
    not_started    = []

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
                "pct"    : f"{offset / size * 100:.1f}%"
            })
        else:
            fully_read.append(filepath)

    # ── Report ───────────────────────────────────────────────────
    total = len(file_sizes)
    log.info(f"── Report ──────────────────────────────")
    log.info(f"Total files    : {total}")
    log.info(f"Fully read     : {len(fully_read)}  ✅")
    log.info(f"Partially read : {len(partially_read)}  ⚠️")
    log.info(f"Not started    : {len(not_started)}  ❌")

    if partially_read:
        log.warning("── Partially read files ────────────────")
        for f in partially_read:
            log.warning(
                f"  {f['file']}\n"
                f"    read: {f['pct']} | "
                f"offset: {f['offset']} | "
                f"size: {f['size']} | "
                f"missing: {f['missing']} bytes"
            )

    if not_started:
        log.error("── Files not started ───────────────────")
        for f in not_started:
            log.error(
                f"  {f['file']}\n"
                f"    size: {f['size']} bytes — never read by Filebeat"
            )

    return {
        "total"         : total,
        "fully_read"    : fully_read,
        "partially_read": partially_read,
        "not_started"   : not_started
    }


if __name__ == "__main__":
    check_completeness(FILES_DIR, REGISTRY_DIR)
