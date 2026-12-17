"""Repeatable SQL-only before/after for Valroot activity page materialization.

Run from the repository root: python3 scripts/benchmark-ledger-page.py
No project data, network, Gradle, or Android runtime is used.
"""

import argparse
import json
from pathlib import Path
import re
import sqlite3
from statistics import median
from time import perf_counter


ACTIVITIES = 20_000
ITERATIONS = 31
SCHEMA = (
    Path(__file__).resolve().parents[1]
    / "core/src/commonMain/kotlin/io/valroot/core/storage/Storage.kt"
)
KEYSET = "SELECT DISTINCT id FROM ledger_activities WHERE id > ? ORDER BY id LIMIT ?"
LATEST = "(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id="
HEADER = "SELECT * FROM ledger_activities WHERE id=? ORDER BY revision DESC LIMIT 1"
DISPLAY_IDS = (
    "SELECT a.id FROM ledger_activities a WHERE a.revision=" + LATEST + "a.id) AND "
    "EXISTS (SELECT 1 FROM ledger_movements m WHERE m.activity_id=a.id "
    "AND m.revision=a.revision AND m.account_id IN (SELECT value FROM json_each(?))) "
    "ORDER BY (a.status='PENDING') DESC, CAST(a.occurred AS INTEGER) DESC, "
    "a.id COLLATE BINARY LIMIT ? OFFSET ?"
)
CHILDREN = (
    ("ledger_movements", "event_id, account_id, asset_id, units, role, counterparty", "position"),
    ("ledger_sources", "source_id", "source_id"),
    ("ledger_unallocated_fees", "position, asset_id, units, reason", "position"),
    ("ledger_fee_candidates", "fee_position, account_id", "fee_position, account_id"),
)


class Fixture:
    def __init__(self, id_suffix):
        self.db = sqlite3.connect(":memory:")
        self.calls = 0
        schema = re.findall(r'"(CREATE TABLE ledger_[a-z_]+ \([^"]+\))"', SCHEMA.read_text())
        self.db.executescript("PRAGMA foreign_keys=ON;" + ";".join(schema))
        with self.db:
            for index in range(ACTIVITIES):
                activity_id = f"activity-{index:06}"
                if index % 7 == 0:
                    activity_id += id_suffix
                for revision in range(12 if index % 17 == 0 else 1):
                    key = activity_id, revision
                    status = "PENDING" if index % 29 == 0 else "CONFIRMED"
                    self.db.execute(
                        "INSERT INTO ledger_activities VALUES (?,?,?,?,?,?,?,?)",
                        (*key, 1000 * index + revision, f"order-{index}", "TRANSFER", status, "decoder", 0),
                    )
                    for pos, account in enumerate(("a", "b")):
                        self.db.execute(
                            "INSERT INTO ledger_movements VALUES (?,?,?,?,?,?,?,?,?)",
                            (*key, pos, f"event-{1-pos}", account, "coin", "123456789012345678901234567891", "TRANSFER", None),
                        )
                        self.db.execute("INSERT INTO ledger_sources VALUES (?,?,?)", (*key, f"source-{pos}"))
                    if index % 3 == 0:
                        for pos in range(2):
                            self.db.execute(
                                "INSERT INTO ledger_unallocated_fees VALUES (?,?,?,?,?,?)",
                                (*key, pos, "coin", str(revision + pos), "MULTIPLE_TRACKED_PAYERS"),
                            )
                            for account in ("a", "b"):
                                self.db.execute("INSERT INTO ledger_fee_candidates VALUES (?,?,?,?)", (*key, pos, account))

    def query(self, sql, arguments):
        self.calls += 1
        return self.db.execute(sql, arguments).fetchall()

    def old_decode(self, ids):
        output = []
        for (activity_id,) in ids:
            (row,) = self.query(HEADER, (activity_id,))
            key = row[:2]
            children = []
            for table, fields, order in CHILDREN[:3]:
                children.append(
                    self.query(f"SELECT {fields} FROM {table} WHERE activity_id=? AND revision=? ORDER BY {order}", key)
                )
            candidates = []
            for position, *_ in children[-1]:
                candidates += self.query(
                    "SELECT fee_position, account_id FROM ledger_fee_candidates WHERE "
                    "activity_id=? AND revision=? AND fee_position=? ORDER BY account_id",
                    (*key, position),
                )
            output.append((row, *children, candidates))
        return output

    def new_decode(self, rows):
        keys = dict(row[:2] for row in rows)
        selected = json.dumps([(activity_id, str(revision)) for activity_id, revision in keys.items()])
        grouped = []
        for table, fields, order in CHILDREN:
            by_id = {}
            for activity_id, _, *data in self.query(
                f"SELECT activity_id, revision, {fields} FROM json_each(?) page CROSS JOIN {table} "
                "ON activity_id=json_extract(page.value, '$[0]') AND revision=json_extract(page.value, '$[1]') "
                f"ORDER BY activity_id, revision, {order}",
                (selected,),
            ):
                by_id.setdefault(activity_id, []).append(tuple(data))
            grouped.append(by_id)
        return [(row, *(by_id.get(row[0], []) for by_id in grouped)) for row in rows]

    def old_page(self):
        return self.old_decode(self.query(KEYSET, ("activity-013000", "128")))

    def new_page(self):
        return self.new_decode(
            self.query(
                f"SELECT a.* FROM ({KEYSET}) page CROSS JOIN ledger_activities a ON a.id=page.id AND "
                "a.revision=" + LATEST + "page.id) ORDER BY page.id",
                ("activity-013000", "128"),
            )
        )

    def old_display(self):
        return self.old_decode(self.query(DISPLAY_IDS, ('["b"]', "50", "99")))

    def new_display(self):
        ids = [row[0] for row in self.query(DISPLAY_IDS, ('["b"]', "50", "99"))]
        return self.new_decode(
            self.query(
                "SELECT a.* FROM json_each(?) page CROSS JOIN ledger_activities a ON a.id=page.value "
                "AND a.revision=" + LATEST + "page.value) ORDER BY page.key",
                (json.dumps(ids),),
            )
        )

    def benchmark(self, label, old, new):
        assert old() == new(), label
        timings = {old: [], new: []}
        calls = {}
        for index in range(ITERATIONS):
            for run in ((old, new) if index % 2 == 0 else (new, old)):
                self.calls = 0
                start = perf_counter()
                run()
                timings[run].append((perf_counter() - start) * 1000)
                calls[run] = self.calls
        before, after = (median(timings[run]) for run in (old, new))
        print(f"{label}: {calls[old]} -> {calls[new]} SELECTs; median {before:.3f} -> {after:.3f} ms")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--series", type=int, default=3)
    parser.add_argument("--unicode", action="store_true", help="Keyset-only: exercise non-ASCII ID handling.")
    args = parser.parse_args()
    if args.series < 1:
        parser.error("--series must be positive")
    # Include quote and backslash characters, but stay inside the journal's ASCII fast-path gate.
    fixture = Fixture(chr(34) + chr(92) + ("é" if args.unicode else ""))
    print(f"SQLite {sqlite3.sqlite_version}; {ACTIVITIES:,} synthetic activities; {ITERATIONS} alternating runs per series")
    print("Synthetic SQL and materialization only. Excludes Kotlin, unchanged counts/classification, and UI.")
    if not args.unicode:
        assert fixture.db.execute("SELECT 1 FROM ledger_activities WHERE id GLOB '*[^ -~]*' LIMIT 1").fetchone() is None
        print("All activities match account b, so the unchanged journal ID selection dominates the broad scope.")
    for series in range(1, args.series + 1):
        print(f"Series {series}")
        fixture.benchmark("128-entry keyset page", fixture.old_page, fixture.new_page)
        if not args.unicode:
            fixture.benchmark("50-entry journal page", fixture.old_display, fixture.new_display)
