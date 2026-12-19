#!/usr/bin/env python3
"""Build a synthetic HELGuilds v1 database for an operator-owned migration rehearsal.

Inputs: an unused directory beneath this repository's build/, the admitted test world's actual
name/key/anchor, optional disposable legacy fixture body UUID and optional UTC timestamp.
Reads only the versioned fixture schema. Outputs
a twelve-table HELGuilds database and a manifest of exact rows, synthetic account UUIDs, the source of the recorded leader UUID and SHA256.
It never contacts a server, reads production data, writes outside build/, replaces existing
files, creates item metadata or claims an actual legacy mannequin exists. The operator must
separately approve staging, preserve existing test data and prove the real import/restart path.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import re
import sqlite3
import uuid
from contextlib import closing
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCHEMA = ROOT / "acceptance/fixtures/helguilds-v1-schema.sql"
NAMESPACE = uuid.UUID("70962f0e-81bb-4a74-9ae7-e5735f2f93cd")


def player_uuid(name: str) -> str:
    """Native offline-mode UUID for a named synthetic fixture account."""
    raw = bytearray(hashlib.md5(f"OfflinePlayer:{name}".encode()).digest())
    raw[6] = (raw[6] & 15) | 48
    raw[8] = (raw[8] & 63) | 128
    return str(uuid.UUID(bytes=bytes(raw)))


def build(output: Path, world_name: str, world_key: str, anchor: tuple[float, float, float],
          at: datetime, fixture_entity_uuid: str | None = None) -> dict:
    """Create one local fixture once; validate the destination and facts before creating it."""
    destination = output.resolve()
    build_root = ROOT / "build"
    if build_root.resolve() != build_root or not destination.is_relative_to(build_root) or destination == build_root:
        raise ValueError("fixture output must be a new directory beneath this repository's build/")
    if destination.exists():
        raise ValueError("fixture output already exists; never overwrite a rehearsal")
    if not re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9_./-]+", world_key):
        raise ValueError("world key must be a namespaced key")
    if not world_name or any(c in world_name for c in "\r\n\0"):
        raise ValueError("actual world name is required")
    if len(anchor) != 3 or not all(math.isfinite(value) for value in anchor):
        raise ValueError("anchor coordinates must be finite")
    if at.tzinfo is None:
        raise ValueError("fixture timestamp must include a timezone")
    timestamp = at.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
    expiry = (at + timedelta(days=3650)).astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
    day = at.astimezone(timezone.utc).date().isoformat()
    schema = SCHEMA.read_text()
    names = ("GuildImportBot", "GuildOldFish", "GuildOldWood")
    players = {name: player_uuid(name) for name in names}
    if fixture_entity_uuid is None:
        legacy_entity = str(uuid.uuid5(NAMESPACE, "synthetic-legacy-miner-body-not-spawned"))
    else:
        parsed = uuid.UUID(fixture_entity_uuid)
        if str(parsed) != fixture_entity_uuid.lower():
            raise ValueError("fixture entity UUID must use the canonical hyphenated form")
        legacy_entity = str(parsed)
    destination.mkdir(parents=True)
    database = destination / "HELGuilds/helguilds.db"
    database.parent.mkdir()
    with closing(sqlite3.connect(database)) as connection, connection:
        connection.executescript(schema)
        for name, guild, xp, level in ((names[0], "miner", 120, 3),
                                      (names[1], "fisher", 250, 2),
                                      (names[2], "lumberjack", 101, 4)):
            connection.execute("INSERT INTO players VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                               (players[name], name, guild, xp, level, timestamp, timestamp, None, 1, 1, 0))
        owner = players[names[0]]
        connection.execute("INSERT INTO assignments VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                           (42, owner, "miner", "mine_stone", "BREAK_BLOCK", "Mine stone", 64, 10, 25,
                            "STONE", "", "", "", "", timestamp, expiry, 0))
        connection.execute("INSERT INTO assignment_streaks VALUES (?,?,?,?,?)", (owner, "miner", 2, day, timestamp))
        connection.execute("INSERT INTO kit_cooldowns VALUES (?,?,?,?)", (owner, "miner", "starter", timestamp))
        connection.execute("INSERT INTO boost_uses VALUES (?,?,?,?,?,?)", (owner, "miner", "haste", day, 1, timestamp))
        connection.execute("INSERT INTO passive_perk_preferences VALUES (?,?,?,?,?)",
                           (owner, "miner", "night_vision", 0, timestamp))
        connection.execute("INSERT INTO leaders VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                           (7001, "miner", world_name, world_key, *anchor, 90, 0, legacy_entity, timestamp))
        connection.execute("INSERT INTO switch_audit VALUES (?,?,?,?,?)", (3, owner, None, "miner", timestamp))
        connection.execute("INSERT INTO guild_stock VALUES (?,?,?,?)", ("miner", "IRON_INGOT", 12, timestamp))
        connection.execute("INSERT INTO guild_potion_stock VALUES (?,?,?,?,?)",
                           ("alchemist", "POTION", "SWIFTNESS", 2, timestamp))
        connection.execute("INSERT INTO guild_work_donations VALUES (?,?,?,?,?)",
                           ("builder", "hall", "OAK_LOG", 30, timestamp))
        connection.execute("INSERT INTO guild_work_placements VALUES (?,?,?,?,?,?,?,?,?,?)",
                           ("builder", "hall", world_name, world_key, math.floor(anchor[0]), math.floor(anchor[1]),
                            math.floor(anchor[2]), 90, owner, timestamp))
        tables = sorted(row[0] for row in connection.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"))
        rows = {table: [dict(zip([column[1] for column in connection.execute(f'PRAGMA table_info({table})')], row))
                        for row in connection.execute(f'SELECT * FROM {table}')]
                for table in tables}
    result = {"kind": "synthetic-helguilds-v1", "database": str(database),
              "database_sha256": hashlib.sha256(database.read_bytes()).hexdigest(),
              "schema_sha256": hashlib.sha256(schema.encode()).hexdigest(), "players": players,
              "leader_owner_after_import": "epicai-guilds:guild-leader/7001",
              "legacy_entity_uuid": legacy_entity,
              "legacy_entity_uuid_source": "generated" if fixture_entity_uuid is None else "operator-supplied",
              "world": {"name": world_name, "key": world_key, "anchor": anchor},
              "rows": rows, "row_counts": {table: len(values) for table, values in rows.items()},
              "expected_guild_renames": {"fisher": "angler", "lumberjack": "forester"}}
    if fixture_entity_uuid is None:
        result["legacy_entity_report_only_not_spawned"] = legacy_entity
    (destination / "manifest.json").write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--world-name", required=True)
    parser.add_argument("--world-key", required=True)
    parser.add_argument("--anchor", nargs=3, type=float, required=True, metavar=("X", "Y", "Z"))
    parser.add_argument("--fixture-entity-uuid",
                        help="UUID of the operator's disposable test mannequin for the legacy leader row")
    parser.add_argument("--at", help="ISO timestamp with timezone; default current UTC")
    args = parser.parse_args()
    try:
        at = datetime.fromisoformat(args.at.replace("Z", "+00:00")) if args.at else datetime.now(timezone.utc)
        result = build(args.output_dir, args.world_name, args.world_key, tuple(args.anchor), at, args.fixture_entity_uuid)
        print(json.dumps({key: value for key, value in result.items() if key != "rows"}, sort_keys=True))
        return 0
    except (ValueError, OSError, sqlite3.Error) as error:
        print(json.dumps({"result": "failed", "reason": str(error)}))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
