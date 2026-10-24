"""Idempotency: claim the key, fingerprint the request, and apply the effect and result in one transaction.

Uses Python's built-in sqlite3 with in-memory databases, so it is SQLite behavior and not PostgreSQL:
SQLite reports "database table is locked" to a second connection, where PostgreSQL would make an
overlapping transaction wait. The "provider" is a stub, not a payment service. No files or network.
Run: python3 idempotency.py   (stdlib only, exits nonzero if an expectation fails)
"""
import hashlib
import itertools
import json
import sqlite3
import sys

_names = itertools.count()


class Crash(Exception):
    pass


class Provider:
    """A stand-in for an external service, with or without support for idempotency keys."""

    def __init__(self, honors_keys):
        self.honors_keys, self.charges, self.seen = honors_keys, 0, set()

    def charge(self, key):
        if self.honors_keys and key in self.seen:
            return
        self.seen.add(key)
        self.charges += 1


def fresh_db():
    uri = f"file:idem{next(_names)}?mode=memory&cache=shared"
    first, second = (sqlite3.connect(uri, uri=True, isolation_level=None, timeout=0) for _ in range(2))
    first.executescript(
        "CREATE TABLE idem(key TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, response TEXT NOT NULL);"
        "CREATE TABLE ledger(id INTEGER PRIMARY KEY AUTOINCREMENT, amount INTEGER NOT NULL);"
    )
    return first, second


def fingerprint(payload):
    return hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


def is_busy_or_locked(exc):
    """True only for SQLITE_BUSY (5) or SQLITE_LOCKED (6), including extended codes."""
    code = getattr(exc, "sqlite_errorcode", None)
    return code is not None and (code & 0xFF) in (5, 6)


def pay(db, key, payload, provider=None, crash_before_commit=False, pause=False):
    """Claim + effect + result in one transaction. A generator so a test can pause before the commit."""
    try:
        db.execute("BEGIN IMMEDIATE")
    except sqlite3.OperationalError as exc:
        if not is_busy_or_locked(exc):
            raise
        return 409, "a request is in progress (SQLite lock; it does not say which key)"
    fp = fingerprint(payload)
    claimed = db.execute(
        "INSERT INTO idem(key, fingerprint, response) VALUES (?, ?, '') ON CONFLICT(key) DO NOTHING", (key, fp)
    ).rowcount
    if not claimed:
        stored_fp, response = db.execute("SELECT fingerprint, response FROM idem WHERE key = ?", (key,)).fetchone()
        db.execute("COMMIT")
        return (200, response) if stored_fp == fp else (422, "key reused with a different payload")
    db.execute("INSERT INTO ledger(amount) VALUES (?)", (payload["amount"],))
    if provider:
        provider.charge(key)
    if pause:
        yield "claimed, effect applied, not committed"
    if crash_before_commit:
        db.execute("ROLLBACK")  # the database discards an open transaction when the client dies
        raise Crash
    response = f"charged {payload['amount']}"
    db.execute("UPDATE idem SET response = ? WHERE key = ?", (response, key))
    db.execute("COMMIT")
    return 201, response


def run(gen):
    try:
        while True:
            next(gen)
    except StopIteration as done:
        return done.value


def ledger_rows(db):
    return db.execute("SELECT COUNT(*) FROM ledger").fetchone()[0]


def main():
    payload = {"amount": 50, "to": "acct-9"}

    # 1. Key recorded as a separate step after the effect: a crash in between repeats the effect.
    db, _ = fresh_db()
    db.execute("INSERT INTO ledger(amount) VALUES (50)")  # effect committed; crash before recording the key
    seen = db.execute("SELECT 1 FROM idem WHERE key = 'k1'").fetchone()
    if not seen:
        db.execute("INSERT INTO ledger(amount) VALUES (50)")  # the retry finds no key and repeats it
    print("separate key step, crash between: ledger rows =", ledger_rows(db))
    assert ledger_rows(db) == 2

    # 2. Atomic claim + effect + result: a crash rolls everything back, so the retry applies it once.
    db, _ = fresh_db()
    try:
        run(pay(db, "k1", payload, crash_before_commit=True))
    except Crash:
        pass
    assert ledger_rows(db) == 0
    print("atomic, crash before commit then retry:", run(pay(db, "k1", payload)), "| rows =", ledger_rows(db))
    print("atomic, second retry:", run(pay(db, "k1", payload)), "| rows =", ledger_rows(db))
    assert ledger_rows(db) == 1

    # 3. Overlap and misuse.
    db, other = fresh_db()
    first = pay(db, "k2", payload, pause=True)
    next(first)  # the first request holds the claim, uncommitted
    print("overlapping retry:", run(pay(other, "k2", payload)))
    assert run(pay(other, "k2", payload))[0] == 409
    run(first)  # the first request commits
    print("retry after commit:", run(pay(other, "k2", payload)))
    print("same key, different payload:", run(pay(other, "k2", {"amount": 5000, "to": "acct-9"})))
    assert run(pay(other, "k2", payload)) == (200, "charged 50")
    assert run(pay(other, "k2", {"amount": 5000, "to": "acct-9"}))[0] == 422 and ledger_rows(db) == 1

    # An unrelated BEGIN failure must propagate, not be relabeled as an in-flight duplicate.
    db, _ = fresh_db()
    db.execute("BEGIN")  # leave a transaction open so that BEGIN IMMEDIATE fails with SQLITE_ERROR
    try:
        run(pay(db, "k-misuse", payload))
        raise AssertionError("expected the BEGIN error to propagate")
    except sqlite3.OperationalError as exc:
        assert "within a transaction" in str(exc) and not is_busy_or_locked(exc)
        print("unrelated BEGIN error propagated:", exc)
    finally:
        db.execute("ROLLBACK")
    assert ledger_rows(db) == 0

    # 4. A local transaction cannot make an external effect atomic.
    for honors in (False, True):
        db, _ = fresh_db()
        provider = Provider(honors_keys=honors)
        try:
            run(pay(db, "k3", payload, provider, crash_before_commit=True))
        except Crash:
            pass
        run(pay(db, "k3", payload, provider))
        print(f"provider honors keys={honors!s:5}: provider charges = {provider.charges}, ledger rows = {ledger_rows(db)}")
        assert provider.charges == (1 if honors else 2) and ledger_rows(db) == 1

    # 5. Retention and fresh keys: the key remembers only while its row exists.
    db, _ = fresh_db()
    run(pay(db, "k4", payload))
    db.execute("DELETE FROM idem WHERE key = 'k4'")  # the retention window passed
    run(pay(db, "k4", payload))
    run(pay(db, "k5-new-key-after-timeout", payload))  # client timed out and invented a new key
    print("after pruning and a fresh key for the same intent: ledger rows =", ledger_rows(db))
    assert ledger_rows(db) == 3


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: an idempotency expectation did not hold", file=sys.stderr)
        raise
    print("ok")
