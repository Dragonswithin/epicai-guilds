#!/usr/bin/env python3
"""The trusted-API probe's pass rules, as pure functions over harness JSON (Scope 5 of the goal).

Responsibility: states what one run of the EpicAI-GuildsAcceptance plugin's TrustedProbe must show.
Input is the run's result JSON and the consistent snapshots taken either side of it, the same
snapshot shape guilds_acceptance_matrix.py reads. Output is a list of failure strings, empty when
the run passes. An external driver runs the probe; this module touches no server, file or clock,
so scripts/test_guilds_acceptance_probe.py proves every rule locally, and the harness's real-stack
test feeds it real results, which is what keeps the two sides' field names in step.

The harness records and this module judges. A run passes only by the one clean path: the mutation
answers `ok`, its replay `replayed` with the exact committed state, the same ID with a changed
payload `operation_id_conflict` with no state, each event fires once, the reads agree with the
callback, and a new operation restores the baseline. Rule sources: the public retry contract on
EpicAiGuildsApi, ai.epic.guilds.spi.MutationBoundary, and the probes of the retired harness at 3a5398d.
"""

from __future__ import annotations

from typing import Any

import guilds_acceptance_matrix as matrix

Result = dict[str, Any]
State = dict[str, Any]

STOCK = "stock"
GUILD_XP = "guild-xp"
DOMAINS = (STOCK, GUILD_XP)
STEPS = ("baseline", "first", "replay", "conflict", "committed-read", "restore", "final-read")
# Tables whose rows a clean run leaves exactly as it found them, stock included.
UNTOUCHED_TABLES = (
    ("players", matrix.PLAYER_COLUMNS),
    ("assignments", matrix.ASSIGNMENT_COLUMNS),
    ("assignment_streaks", matrix.STREAK_COLUMNS),
    ("kit_cooldowns", matrix.KIT_COLUMNS),
    ("boost_uses", matrix.BOOST_COLUMNS),
)
MEMBER_BOUNDARY = ("playerUuid", "guildId", "joinedAt", "lastSwitchAt")


def expected_target(domain: str, player_uuid: str, guild: str | None, item: str | None) -> str:
    """The `target` a run for these inputs reports; guilds are lower case, items upper case."""
    if domain == STOCK:
        return f"{guild}/{item.upper() if item else item}"
    return player_uuid.lower()


def _step(result: Result, name: str) -> dict[str, Any]:
    return next(step for step in result["steps"] if step["step"] == name)


def _flat_stock(state: State) -> dict[str, int]:
    return state["materials"] | state["potions"]


def _stock_delta(before: State, after: State) -> dict[str, int]:
    old, new = _flat_stock(before), _flat_stock(after)
    return {
        key: new.get(key, 0) - old.get(key, 0)
        for key in old.keys() | new.keys()
        if new.get(key, 0) != old.get(key, 0)
    }


def _check_codes(result: Result) -> list[str]:
    """The answers that make a replay a replay and a conflict a conflict."""
    failures: list[str] = []
    first = _step(result, "first")
    if first["success"] is not True or first["code"] != "ok":
        failures.append(f"first answered {first['code']}, not ok")
    replay = _step(result, "replay")
    if replay["success"] is not True or replay["code"] != "replayed":
        failures.append(f"replay answered {replay['code']}, not replayed")
    if replay["state"] != first["state"]:
        failures.append("replay did not return the exact committed state")
    conflict = _step(result, "conflict")
    if conflict["success"] is not False or conflict["code"] != "operation_id_conflict":
        failures.append(f"conflict answered {conflict['code']}, not operation_id_conflict")
    if conflict["state"] is not None:
        failures.append("conflict returned a state")
    read = _step(result, "committed-read")
    if read["success"] is not True or read["state"] != first["state"]:
        failures.append("the committed read does not agree with the callback")
    restore = _step(result, "restore")
    if restore["success"] is not True or restore["code"] != "ok":
        failures.append(f"restore answered {restore['code']}, not ok")
    if _step(result, "final-read")["success"] is not True:
        failures.append("the final read failed")
    return failures


def _check_stock_run(result: Result, item: str) -> list[str]:
    failures: list[str] = []
    baseline = _step(result, "baseline")["state"]
    first = _step(result, "first")["state"]
    final = _step(result, "final-read")["state"]
    delta = _stock_delta(baseline, first)
    if delta != {item.upper(): 1}:
        failures.append(f"the mutation's stock delta is {delta}, not one {item.upper()}")
    if final != baseline:
        failures.append("the final read is not the exact baseline")
    if _step(result, "restore")["state"] != final:
        failures.append("the restore's callback does not agree with the final read")
    mutation = result["events"]["mutation"]
    restore = result["events"]["restore"]
    for name, bucket, action, state in (("mutation", mutation, "ADD", first), ("restore", restore, "REMOVE", final)):
        if (bucket["attempts"], bucket["committed"]) != (1, 1):
            failures.append(f"{name} events were {bucket['attempts']}/{bucket['committed']}, not 1/1")
            continue
        if bucket["attemptPayload"]["action"] != action or bucket["committedPayload"]["action"] != action:
            failures.append(f"{name} events did not report {action}")
        if bucket["committedPayload"]["state"] != state:
            failures.append(f"the committed {name} event does not carry the committed state")
    return failures


def _check_xp_event(name: str, bucket: dict[str, Any], old: State, new: State, player: State) -> list[str]:
    if (bucket["attempts"], bucket["committed"]) != (1, 0):
        return [f"{name} events were {bucket['attempts']}/{bucket['committed']}, not 1/0"]
    payload = bucket["attemptPayload"]
    expected = {
        "playerUuid": player["playerUuid"],
        "playerName": player["playerName"],
        "online": True,
        "guildId": player["guildId"],
        "oldGuildXp": old["guildXp"],
        "newGuildXp": new["guildXp"],
        "oldGuildLevel": old["guildLevel"],
        "newGuildLevel": new["guildLevel"],
    }
    return [] if payload == expected else [f"the {name} event does not match the committed change"]


def _check_xp_run(result: Result) -> list[str]:
    failures: list[str] = []
    baseline = _step(result, "baseline")["state"]
    first = _step(result, "first")["state"]
    final = _step(result, "final-read")["state"]
    if first["guildXp"] != baseline["guildXp"] + 1:
        failures.append(f"Guild XP went {baseline['guildXp']} to {first['guildXp']}, not up by one")
    for field in MEMBER_BOUNDARY:
        if first[field] != baseline[field]:
            failures.append(f"the mutation changed {field}")
    if {key: value for key, value in final.items() if key != "updatedAt"} != {
        key: value for key, value in baseline.items() if key != "updatedAt"
    }:
        failures.append("the final read is not the baseline")
    if _step(result, "restore")["state"] != final:
        failures.append("the restore's callback does not agree with the final read")
    for name in ("baseline", "first", "replay", "committed-read", "restore", "final-read"):
        step = _step(result, name)
        if step["cache"] != step["state"]:
            failures.append(f"the cache does not match the {name} state")
    if _step(result, "conflict")["cache"] != first:
        failures.append("the conflict moved the cache")
    events = result["events"]
    failures += _check_xp_event("mutation", events["mutation"], baseline, first, first)
    failures += _check_xp_event("restore", events["restore"], first, final, first)
    return failures


def check_result(result: Result, domain: str, target: str) -> list[str]:
    """Every rule for one finished run; a run that left the clean path fails on that alone."""
    failures: list[str] = []
    if result.get("status") != "FINISHED":
        return [f"the probe did not finish: {result.get('status')}"]
    if result["domain"] != domain or result["target"] != target:
        return [f"the result is for {result['domain']} {result['target']}, not {domain} {target}"]
    if result["stopped"] is not None:
        failures.append(f"the run stopped: {result['stopped']}")
    if result["restored"] is not True:
        failures.append("the run did not restore the baseline; inspect the state before continuing")
    if result["events"]["foreign"]:
        failures.append(f"isolation was lost: {result['events']['foreign']}")
    steps = tuple(step["step"] for step in result["steps"])
    if steps != STEPS:
        failures.append(f"the run took steps {list(steps)}, not {list(STEPS)}")
        return failures
    failures += _check_codes(result)
    if not failures:
        failures += _check_stock_run(result, target.split("/", 1)[1]) if domain == STOCK else _check_xp_run(result)
    return failures


def check_capture(snapshot: matrix.Snapshot, label: str, domain: str) -> list[str]:
    """A capture either side of a run: consistent, with the isolation that domain needs."""
    if domain == GUILD_XP:
        return matrix.check_snapshot(snapshot, label)
    if snapshot.get("status") != "PASS" or snapshot.get("consistent") is not True:
        return [f"{label}: snapshot is not consistent: {snapshot.get('error')}"]
    if snapshot.get("onlineCount") != 0:
        return [f"{label}: a stock probe needs an empty server"]
    return []


def _stock_rows(snapshot: matrix.Snapshot) -> set[tuple[Any, ...]]:
    return {
        (row["guild_id"], row["material"], row.get("potion_type"), row["amount"])
        for table in ("guild_stock", "guild_potion_stock")
        for row in matrix.rows(snapshot, table)
        if row["amount"] != 0
    }


def _table_rows(snapshot: matrix.Snapshot, table: str, columns: tuple[str, ...]) -> list[tuple[Any, ...]]:
    return [tuple(row[column] for column in columns) for row in matrix.rows(snapshot, table)]


def _effect_kinds(snapshot: matrix.Snapshot) -> list[tuple[str, int]]:
    """Effects without their duration, which runs down between any two captures."""
    return [(effect["type"], effect["amplifier"]) for effect in snapshot["effects"]]


def check_untouched(before: matrix.Snapshot, after: matrix.Snapshot, domain: str) -> list[str]:
    """SQLite's own view of a clean run, which the public reads inside the run cannot vouch for."""
    failures: list[str] = []
    for table, columns in UNTOUCHED_TABLES:
        if _table_rows(before, table, columns) != _table_rows(after, table, columns):
            failures.append(f"{table} changed across the probe")
    for table in matrix.RECEIPT_TABLES:
        if matrix.rows(before, table) != matrix.rows(after, table):
            failures.append(f"{table} changed across the probe")
    if _stock_rows(before) != _stock_rows(after):
        failures.append(f"stock changed across the probe: {_stock_rows(before) ^ _stock_rows(after)}")
    if before["events"] != after["events"]:
        failures.append("a player's committed event fired during the probe")
    if domain == GUILD_XP:
        if before["inventory"]["fullSha256"] != after["inventory"]["fullSha256"]:
            failures.append("the inventory changed across the probe")
        if _effect_kinds(before) != _effect_kinds(after):
            failures.append("potion effects changed across the probe")
        if before["markers"] != after["markers"]:
            failures.append("player-data markers changed across the probe")
    return failures
