#!/usr/bin/env python3
"""The 14-case restart matrix and its convergence rules, as pure functions over snapshots.

Responsibility: states what each case of the restart matrix must show. Input is the
snapshot JSON that the EpicAI-GuildsAcceptance plugin's SnapshotCollector writes (see
the restart procedure): a baseline before the action, a tripped capture at the
checkpoint, and an after capture once the player has joined fresh. Output is a list of failure
strings, empty when the rule holds. An external driver runs the case; this module touches no
server, file or clock, so scripts/test_guilds_acceptance_matrix.py proves every rule locally.

Case numbers are run order, not the goal's table order: a single fixture player in one guild can
walk them in sequence, because each case leaves the state the next one needs (a settled paid join
before any member action, a settled Kit claim before its package opens).

Rule sources: the recovery policies named in ai.epic.guilds.spi.MutationBoundary and the retired
runbook at 3a5398d. A DEBITED or APPLIED case may take one provisional step: the receipt stays
COMMITTED (package: APPLIED) with the intended delta present once and its marker now persisted, and
one more fresh join must then finish it. A third join is a failure. Before the paid-membership
restart, both boundaries must still show the original progress and stock; DEBITED also requires
the exact inventory delta of the tripped operation's reserved payment.
"""

from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
from typing import Any

Snapshot = dict[str, Any]

PAID_MARKER = "paid_membership_operation"
ASSIGNMENT_MARKER = "assignment_turnin_operations"
BENEFIT_MARKER = "atomic_benefit_sequence"
PACKAGE_MARKER = "kit_package_unpack_journal"
RECEIPT_TABLES = (
    "paid_membership_receipts",
    "assignment_turn_in_receipts",
    "atomic_benefit_receipts",
    "kit_package_unpack_receipts",
)
TERMINAL_STATES = ("SETTLED", "CANCELLED")
PLAYER_COLUMNS = ("guild_id", "guild_xp", "level")
ASSIGNMENT_COLUMNS = ("id", "task_id", "goal", "progress", "xp", "turned_in")
STREAK_COLUMNS = ("guild_id", "streak_days", "last_completion_date")
KIT_COLUMNS = ("guild_id", "kit_id", "last_claimed_at")
BOOST_COLUMNS = ("guild_id", "boost_key", "use_date", "uses")
EVENT_COUNTERS = ("assignment", "kit", "boost", "materialShop", "potionShop")


@dataclass(frozen=True)
class RestartCase:
    """One row of the matrix."""

    number: int
    checkpoint: str
    kind: str | None
    action: str
    family: str
    receipt_table: str
    before_state: str
    terminal_state: str

    @property
    def slug(self) -> str:
        """Stable lower-case name: the bot scenario file stem for this case."""
        name = self.checkpoint if self.kind is None else f"{self.checkpoint}_{self.kind}"
        return name.lower()

    @property
    def provisional_state(self) -> str | None:
        """The one nonterminal state a first join may leave, or None for a PREPARED case."""
        if self.before_state == "PREPARED":
            return None
        return "APPLIED" if self.family == "package" else "COMMITTED"


def _paid(number: int, checkpoint: str, before: str, terminal: str) -> RestartCase:
    return RestartCase(number, checkpoint, None, "paid join through the guildmaster menu", "paid",
                       "paid_membership_receipts", before, terminal)


def _benefit(number: int, checkpoint: str, kind: str, action: str, before: str, terminal: str) -> RestartCase:
    return RestartCase(number, checkpoint, kind, action, "benefit", "atomic_benefit_receipts",
                       before, terminal)


def _package(number: int, checkpoint: str, before: str, terminal: str) -> RestartCase:
    return RestartCase(number, checkpoint, None, "open the claimed Kit package", "package",
                       "kit_package_unpack_receipts", before, terminal)


def _assignment(number: int, checkpoint: str, before: str, terminal: str) -> RestartCase:
    return RestartCase(number, checkpoint, None, "delivery turn-in through the guildmaster menu",
                       "assignment", "assignment_turn_in_receipts", before, terminal)


_KIT = "claim a Kit in the /guild menu"
_BOOST = "use a Boost in the /guild menu"
_MATERIAL = "buy a material offer in the guildmaster Shop"
_POTION = "buy a potion offer in the guildmaster Shop"

CASES: tuple[RestartCase, ...] = (
    _paid(1, "PAID_MEMBERSHIP_PREPARED", "PREPARED", "CANCELLED"),
    _paid(2, "PAID_MEMBERSHIP_DEBITED", "DEBITED", "SETTLED"),
    _benefit(3, "ATOMIC_BENEFIT_PREPARED", "KIT_CLAIM", _KIT, "PREPARED", "CANCELLED"),
    _benefit(4, "ATOMIC_BENEFIT_APPLIED", "KIT_CLAIM", _KIT, "APPLIED", "SETTLED"),
    _package(5, "KIT_PACKAGE_UNPACK_PREPARED", "PREPARED", "CANCELLED"),
    _package(6, "KIT_PACKAGE_UNPACK_APPLIED", "APPLIED", "SETTLED"),
    _benefit(7, "ATOMIC_BENEFIT_PREPARED", "BOOST_USE", _BOOST, "PREPARED", "CANCELLED"),
    _benefit(8, "ATOMIC_BENEFIT_APPLIED", "BOOST_USE", _BOOST, "APPLIED", "SETTLED"),
    _benefit(9, "ATOMIC_BENEFIT_PREPARED", "SHOP_MATERIAL_PURCHASE", _MATERIAL, "PREPARED", "CANCELLED"),
    _benefit(10, "ATOMIC_BENEFIT_APPLIED", "SHOP_MATERIAL_PURCHASE", _MATERIAL, "APPLIED", "SETTLED"),
    _benefit(11, "ATOMIC_BENEFIT_PREPARED", "SHOP_POTION_PURCHASE", _POTION, "PREPARED", "CANCELLED"),
    _benefit(12, "ATOMIC_BENEFIT_APPLIED", "SHOP_POTION_PURCHASE", _POTION, "APPLIED", "SETTLED"),
    _assignment(13, "ASSIGNMENT_TURN_IN_PREPARED", "PREPARED", "CANCELLED"),
    _assignment(14, "ASSIGNMENT_TURN_IN_DEBITED", "DEBITED", "SETTLED"),
)


@dataclass(frozen=True)
class Verdict:
    """The outcome of one after-join evaluation: converged, provisional or failed."""

    status: str
    failures: tuple[str, ...] = ()


def case_by_number(number: int) -> RestartCase:
    """Returns the case, or raises ValueError for a number outside the matrix."""
    for case in CASES:
        if case.number == number:
            return case
    raise ValueError(f"no restart case {number}; the matrix has 1..{len(CASES)}")


def rows(snapshot: Snapshot, table: str) -> list[dict[str, Any]]:
    """The named table's rows; a snapshot always carries every table it was asked for."""
    return snapshot["database"][table]


def receipt(snapshot: Snapshot, case: RestartCase, operation_id: str) -> dict[str, Any] | None:
    """The case's receipt for this operation, or None."""
    for row in rows(snapshot, case.receipt_table):
        if row["operation_id"] == operation_id:
            return row
    return None


def _view(snapshot: Snapshot, table: str, columns: tuple[str, ...]) -> list[tuple[Any, ...]]:
    return [tuple(row[column] for column in columns) for row in rows(snapshot, table)]


def _stock(snapshot: Snapshot) -> Counter:
    stock: Counter = Counter()
    for row in rows(snapshot, "guild_stock"):
        stock[(row["guild_id"], row["material"], None)] = row["amount"]
    for row in rows(snapshot, "guild_potion_stock"):
        stock[(row["guild_id"], row["material"], row["potion_type"])] = row["amount"]
    return Counter({key: amount for key, amount in stock.items() if amount != 0})


def _stock_delta(before: Snapshot, after: Snapshot) -> Counter:
    delta: Counter = Counter()
    delta.update(_stock(after))
    delta.subtract(_stock(before))
    return Counter({key: amount for key, amount in delta.items() if amount != 0})


def _sha(snapshot: Snapshot) -> str:
    return snapshot["inventory"]["fullSha256"]


def _counts(snapshot: Snapshot) -> Counter:
    return Counter(snapshot["inventory"]["counts"])


def _effects(snapshot: Snapshot) -> list[tuple[str, int]]:
    return [(effect["type"], effect["amplifier"]) for effect in snapshot["effects"]]


def _marker(snapshot: Snapshot, name: str) -> dict[str, Any]:
    return snapshot["markers"][name]


def _watermark(snapshot: Snapshot) -> int | None:
    return _marker(snapshot, BENEFIT_MARKER)["watermark"]


def _operations(snapshot: Snapshot) -> set[str]:
    return {row["operation_id"] for table in RECEIPT_TABLES for row in rows(snapshot, table)}


def check_snapshot(snapshot: Snapshot, label: str) -> list[str]:
    """Rules every online capture must meet before its contents mean anything."""
    failures: list[str] = []
    if snapshot.get("status") != "PASS" or snapshot.get("consistent") is not True:
        failures.append(f"{label}: snapshot is not consistent: {snapshot.get('error')}")
        return failures
    if snapshot.get("online") is not True:
        failures.append(f"{label}: the fixture player is not online")
        return failures
    if snapshot.get("onlineCount") != 1:
        failures.append(f"{label}: {snapshot.get('onlineCount')} players online; the fixture must be alone")
    api = snapshot["api"]
    if api["ok"] is not True:
        failures.append(f"{label}: public API reads failed: {api['code']}")
    if api["cacheEqual"] is not True:
        failures.append(f"{label}: public member and cached member differ")
    if api["matchesDatabase"] is not True:
        failures.append(f"{label}: public member and players row differ")
    for name, marker in snapshot["markers"].items():
        if marker["state"] == "malformed":
            failures.append(f"{label}: marker {name} is malformed")
    return failures


def check_before_restart(
    case: RestartCase,
    baseline: Snapshot,
    tripped: Snapshot,
    trip: dict[str, Any],
) -> list[str]:
    """The named boundary must be exactly where the trip says, with nothing published."""
    failures = check_snapshot(tripped, "tripped")
    if failures:
        return failures
    if trip.get("checkpoint") != case.checkpoint or trip.get("kind") != case.kind:
        failures.append(f"tripped {trip.get('checkpoint')}/{trip.get('kind')}, not this case")
    operation = trip.get("operationId")
    row = receipt(tripped, case, operation)
    if row is None:
        failures.append(f"no {case.receipt_table} row for operation {operation}")
        return failures
    if row["state"] != case.before_state:
        failures.append(f"receipt is {row['state']}, expected {case.before_state}")
    if tripped["events"] != baseline["events"]:
        failures.append("a committed event was published before the restart")
    if case.family == "paid":
        if _view(tripped, "players", PLAYER_COLUMNS) != _view(baseline, "players", PLAYER_COLUMNS):
            failures.append("membership or progress changed before the paid membership commit")
        if _stock(baseline) != _stock(tripped):
            failures.append(f"stock moved before the paid membership commit: {dict(_stock_delta(baseline, tripped))}")
        debits = _operation_rows(tripped, "paid_membership_receipt_debits", operation)
        if not debits:
            failures.append("the paid membership receipt has no reserved payment")
        elif case.before_state == "DEBITED":
            failures.extend(_check_debited_once(baseline, tripped, _item_totals(debits)))
    if case.before_state == "PREPARED":
        if tripped["markers"] != baseline["markers"]:
            failures.append("a PREPARED case changed a player-data marker")
        if _sha(tripped) != _sha(baseline):
            failures.append("a PREPARED case changed the inventory")
        if _effects(tripped) != _effects(baseline):
            failures.append("a PREPARED case changed potion effects")
        return failures
    failures.extend(_check_handoff_evidence(case, baseline, tripped, row, operation))
    return failures


def _check_handoff_evidence(
    case: RestartCase,
    baseline: Snapshot,
    tripped: Snapshot,
    row: dict[str, Any],
    operation: str,
) -> list[str]:
    """What a DEBITED or APPLIED boundary must already show, shared with the provisional step."""
    failures: list[str] = []
    if case.family == "paid" and _marker(tripped, PAID_MARKER)["operations"] != [operation]:
        failures.append("the paid marker does not name this operation")
    if case.family == "assignment" and operation not in _marker(tripped, ASSIGNMENT_MARKER)["operations"]:
        failures.append("the Assignment marker does not name this operation")
    if case.family == "package" and _marker(tripped, PACKAGE_MARKER)["operations"] != [operation]:
        failures.append("the Kit-package marker does not name this operation")
    if case.family == "benefit" and _watermark(tripped) != row["player_sequence"]:
        failures.append(
            f"watermark {_watermark(tripped)} is not the receipt's sequence {row['player_sequence']}")
    if case.kind == "BOOST_USE":
        if _effects(tripped) == _effects(baseline):
            failures.append("the Boost effect never reached the player")
    elif _sha(tripped) == _sha(baseline):
        failures.append("the hand-off never reached the inventory")
    return failures


def check_after_join(
    case: RestartCase,
    baseline: Snapshot,
    tripped: Snapshot,
    after: Snapshot,
    operation: str,
    join_number: int,
) -> Verdict:
    """Evaluates one fresh join: converged, one allowed provisional step, or failed."""
    failures = check_snapshot(after, "after")
    if failures:
        return Verdict("failed", tuple(failures))
    if after["bootId"] == tripped["bootId"]:
        return Verdict("failed", ("the server did not restart between the trip and this join",))
    failures.extend(_check_no_synthetic_event(after))
    row = receipt(after, case, operation)
    if row is None:
        return Verdict("failed", tuple(failures + [f"operation {operation} has no receipt"]))
    extra = _operations(after) - _operations(baseline) - {operation}
    if extra:
        failures.append(f"operations other than this case appeared: {sorted(extra)}")
    state = row["state"]
    if state == case.provisional_state and join_number == 1:
        failures.extend(_check_handoff_evidence(case, baseline, after, row, operation))
        if _sha(after) != _sha(tripped):
            failures.append("the provisional state lost the exact hand-off")
        return Verdict("failed" if failures else "provisional", tuple(failures))
    if state != case.terminal_state:
        return Verdict("failed", tuple(failures + [f"receipt is {state}, expected {case.terminal_state}"]))
    failures.extend(_check_clean_receipts(after))
    failures.extend(_check_terminal_markers(case, baseline, after, row))
    if case.terminal_state == "CANCELLED":
        failures.extend(_check_unchanged(baseline, after))
    else:
        failures.extend(_check_settled(case, baseline, tripped, after, row, operation))
    return Verdict("failed" if failures else "converged", tuple(failures))


def _check_no_synthetic_event(after: Snapshot) -> list[str]:
    events = after["events"]
    moved = [name for name in EVENT_COUNTERS if events[name] != 0]
    if moved or events["operationIds"]:
        return [f"recovery published committed events: {moved}"]
    return []


def _check_clean_receipts(after: Snapshot) -> list[str]:
    failures: list[str] = []
    for table in RECEIPT_TABLES:
        for row in rows(after, table):
            if row["state"] not in TERMINAL_STATES:
                failures.append(f"{table} {row['operation_id']} is still {row['state']}")
            if row.get("player_data_ambiguous", 0) != 0:
                failures.append(f"{table} {row['operation_id']} is quarantined as ambiguous")
    return failures


def _check_terminal_markers(
    case: RestartCase,
    baseline: Snapshot,
    after: Snapshot,
    row: dict[str, Any],
) -> list[str]:
    failures: list[str] = []
    for name in (PAID_MARKER, ASSIGNMENT_MARKER, PACKAGE_MARKER):
        if _marker(after, name)["state"] != "absent":
            failures.append(f"marker {name} is still present at terminal state")
    if case.family == "benefit" and case.terminal_state == "SETTLED":
        expected = row["player_sequence"]
    else:
        expected = _watermark(baseline)
    if _watermark(after) != expected:
        failures.append(f"watermark {_watermark(after)}, expected {expected}")
    return failures


def _check_unchanged(baseline: Snapshot, after: Snapshot) -> list[str]:
    """A CANCELLED case leaves the player and every guild exactly as the baseline had them."""
    failures: list[str] = []
    for table, columns in (
        ("players", PLAYER_COLUMNS),
        ("assignments", ASSIGNMENT_COLUMNS),
        ("assignment_streaks", STREAK_COLUMNS),
        ("kit_cooldowns", KIT_COLUMNS),
        ("boost_uses", BOOST_COLUMNS),
    ):
        if _view(baseline, table, columns) != _view(after, table, columns):
            failures.append(f"{table} changed in a CANCELLED case")
    if _stock(baseline) != _stock(after):
        failures.append(f"stock changed in a CANCELLED case: {dict(_stock_delta(baseline, after))}")
    if _sha(baseline) != _sha(after):
        failures.append("inventory changed in a CANCELLED case")
    if _effects(baseline) != _effects(after):
        failures.append("potion effects changed in a CANCELLED case")
    return failures


def _item_totals(items: list[dict[str, Any]]) -> Counter:
    totals: Counter = Counter()
    for item in items:
        totals[item["material"]] += item["amount"]
    return totals


def _operation_rows(snapshot: Snapshot, table: str, operation: str) -> list[dict[str, Any]]:
    return [row for row in rows(snapshot, table) if row["operation_id"] == operation]


def _check_debited_once(baseline: Snapshot, after: Snapshot, expected: Counter) -> list[str]:
    removed: Counter = Counter()
    removed.update(_counts(baseline))
    removed.subtract(_counts(after))
    positive = Counter({key: amount for key, amount in removed.items() if amount != 0})
    if positive != expected:
        return [f"inventory moved {dict(positive)}, the receipt says {dict(expected)}"]
    return []


def _check_stock_credit(
    baseline: Snapshot,
    after: Snapshot,
    guild: str,
    items: list[dict[str, Any]],
) -> list[str]:
    expected: Counter = Counter()
    for item in items:
        expected[(guild, item["material"], item.get("potion_type"))] += item["amount"]
    actual = _stock_delta(baseline, after)
    if actual != expected:
        return [f"stock moved {dict(actual)}, the receipt says {dict(expected)}"]
    return []


def _check_settled(
    case: RestartCase,
    baseline: Snapshot,
    tripped: Snapshot,
    after: Snapshot,
    row: dict[str, Any],
    operation: str,
) -> list[str]:
    """Exactly-once evidence for a SETTLED case, from the receipt's own child rows."""
    failures: list[str] = []
    if case.kind == "BOOST_USE":
        if _effects(after) != _effects(tripped):
            failures.append("the Boost effect did not survive exactly as handed off")
    elif _sha(after) != _sha(tripped):
        failures.append("the inventory is not exactly the hand-off from before the restart")
    if case.family == "paid":
        failures.extend(_check_paid_settled(baseline, after, row, operation))
    elif case.family == "assignment":
        failures.extend(_check_assignment_settled(baseline, after, row, operation))
    elif case.family == "benefit":
        failures.extend(_check_benefit_settled(case, baseline, after, row))
    return failures


def _check_paid_settled(
    baseline: Snapshot,
    after: Snapshot,
    row: dict[str, Any],
    operation: str,
) -> list[str]:
    failures: list[str] = []
    guild = rows(after, "players")[0]["guild_id"]
    if guild != row["target_guild_id"]:
        failures.append(f"member of {guild}, expected {row['target_guild_id']}")
    debits = _operation_rows(after, "paid_membership_receipt_debits", operation)
    failures.extend(_check_debited_once(baseline, after, _item_totals(debits)))
    stock = _operation_rows(after, "paid_membership_receipt_stock", operation)
    failures.extend(_check_stock_credit(baseline, after, row["target_guild_id"], stock))
    return failures


def _check_assignment_settled(
    baseline: Snapshot,
    after: Snapshot,
    row: dict[str, Any],
    operation: str,
) -> list[str]:
    failures: list[str] = []
    items = _operation_rows(after, "assignment_turn_in_receipt_delivery_items", operation)
    failures.extend(_check_debited_once(baseline, after, _item_totals(items)))
    stock = _operation_rows(after, "assignment_turn_in_receipt_stock", operation)
    failures.extend(_check_stock_credit(baseline, after, row["expected_guild_id"], stock))
    assignments = {assignment["id"]: assignment for assignment in rows(after, "assignments")}
    for delivery in _operation_rows(after, "assignment_turn_in_receipt_deliveries", operation):
        assignment = assignments.get(delivery["assignment_id"])
        if assignment is None or assignment["progress"] != delivery["new_progress"]:
            failures.append(f"Assignment {delivery['assignment_id']} did not reach its delivered progress")
    if rows(after, "players")[0]["guild_xp"] <= rows(baseline, "players")[0]["guild_xp"]:
        failures.append("the turn-in earned no Guild XP")
    return failures


def _check_benefit_settled(
    case: RestartCase,
    baseline: Snapshot,
    after: Snapshot,
    row: dict[str, Any],
) -> list[str]:
    guild, subject = row["guild_id"], row["subject"]
    if case.kind == "KIT_CLAIM":
        claimed = [cooldown for cooldown in rows(after, "kit_cooldowns")
                   if (cooldown["guild_id"], cooldown["kit_id"]) == (guild, subject)]
        earlier = _view(baseline, "kit_cooldowns", KIT_COLUMNS)
        fresh = [item for item in claimed
                 if tuple(item[column] for column in KIT_COLUMNS) not in earlier]
        return [] if len(fresh) == 1 else [f"Kit {subject} has no fresh cooldown"]
    if case.kind == "BOOST_USE":
        date = row["boost_date"]

        def uses(snapshot: Snapshot) -> int:
            return sum(use["uses"] for use in rows(snapshot, "boost_uses")
                       if (use["guild_id"], use["boost_key"], use["use_date"]) == (guild, subject, date))

        if uses(after) != uses(baseline) + 1:
            return [f"Boost {subject} went from {uses(baseline)} to {uses(after)} uses"]
        return []
    variant = row["variant"]
    expected = Counter({(guild, subject, variant): -row["shop_quantity"]})
    actual = _stock_delta(baseline, after)
    return [] if actual == expected else [f"stock moved {dict(actual)}, expected {dict(expected)}"]
