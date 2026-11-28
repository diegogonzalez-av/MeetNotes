"""Tiny SQLite store: the job queue and push subscriptions."""
from __future__ import annotations

import sqlite3
import time

SCHEMA = """
CREATE TABLE IF NOT EXISTS jobs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    original_name TEXT NOT NULL,
    audio_path TEXT,                          -- NULL once the audio is deleted
    context TEXT NOT NULL DEFAULT '',
    forced_lang TEXT,                         -- 'en' | 'es' | NULL (auto)
    received_at REAL NOT NULL,
    not_before REAL NOT NULL,                 -- don't start before (edit window)
    status TEXT NOT NULL DEFAULT 'queued',    -- queued | processing | done | failed
    stage TEXT NOT NULL DEFAULT '',
    started_at REAL,
    finished_at REAL,
    error TEXT,
    title TEXT,
    language TEXT,
    duration REAL,
    folder TEXT,                              -- results folder
    has_transcript INTEGER NOT NULL DEFAULT 0,
    client_id TEXT                            -- set by the Android app (idempotent uploads)
);
CREATE UNIQUE INDEX IF NOT EXISTS jobs_client_id ON jobs(client_id) WHERE client_id IS NOT NULL;
CREATE TABLE IF NOT EXISTS push_subs (
    endpoint TEXT PRIMARY KEY,
    data TEXT NOT NULL
);
"""

EDITABLE = {"context", "forced_lang"}


class JobDB:
    def __init__(self, path: str):
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.executescript(SCHEMA)

    # ----- jobs -----
    def add(self, original_name: str, audio_path: str, context: str, forced_lang: str | None,
            delay_s: float, client_id: str | None = None) -> int:
        now = time.time()
        cur = self.conn.execute(
            "INSERT INTO jobs (original_name, audio_path, context, forced_lang,"
            " received_at, not_before, client_id) VALUES (?,?,?,?,?,?,?)",
            (original_name, audio_path, context, forced_lang, now, now + delay_s, client_id))
        return int(cur.lastrowid)

    def by_client_id(self, client_id: str) -> sqlite3.Row | None:
        return self.conn.execute("SELECT * FROM jobs WHERE client_id=?", (client_id,)).fetchone()

    def get(self, job_id: int) -> sqlite3.Row | None:
        return self.conn.execute("SELECT * FROM jobs WHERE id=?", (job_id,)).fetchone()

    def all(self) -> list[sqlite3.Row]:
        return self.conn.execute("SELECT * FROM jobs ORDER BY id DESC").fetchall()

    def next_ready(self) -> sqlite3.Row | None:
        return self.conn.execute(
            "SELECT * FROM jobs WHERE status='queued' AND not_before<=? ORDER BY id LIMIT 1",
            (time.time(),)).fetchone()

    def seconds_to_next(self) -> float | None:
        row = self.conn.execute(
            "SELECT MIN(not_before) FROM jobs WHERE status='queued'").fetchone()
        return None if row[0] is None else max(0.0, row[0] - time.time())

    def update(self, job_id: int, **fields) -> None:
        cols = ", ".join(f"{k}=?" for k in fields)
        self.conn.execute(f"UPDATE jobs SET {cols} WHERE id=?", (*fields.values(), job_id))

    def edit_queued(self, job_id: int, **fields) -> bool:
        fields = {k: v for k, v in fields.items() if k in EDITABLE}
        if not fields:
            return False
        cols = ", ".join(f"{k}=?" for k in fields)
        cur = self.conn.execute(f"UPDATE jobs SET {cols} WHERE id=? AND status='queued'",
                                (*fields.values(), job_id))
        return cur.rowcount == 1

    def start_now(self, job_id: int) -> bool:
        cur = self.conn.execute(
            "UPDATE jobs SET not_before=? WHERE id=? AND status='queued'", (time.time(), job_id))
        return cur.rowcount == 1

    def requeue(self, job_id: int) -> bool:
        cur = self.conn.execute(
            "UPDATE jobs SET status='queued', stage='', error=NULL, not_before=? "
            "WHERE id=? AND status='failed' AND audio_path IS NOT NULL", (time.time(), job_id))
        return cur.rowcount == 1

    def requeue_interrupted(self) -> int:
        cur = self.conn.execute(
            "UPDATE jobs SET status='queued', stage='' WHERE status='processing'")
        return cur.rowcount

    def expired(self, older_than_s: float) -> list[sqlite3.Row]:
        return self.conn.execute(
            "SELECT * FROM jobs WHERE status IN ('done','failed') AND finished_at<?",
            (time.time() - older_than_s,)).fetchall()

    def delete(self, job_id: int) -> None:
        self.conn.execute("DELETE FROM jobs WHERE id=?", (job_id,))

    # ----- push subscriptions -----
    def add_sub(self, endpoint: str, data: str) -> None:
        self.conn.execute("INSERT OR REPLACE INTO push_subs (endpoint, data) VALUES (?,?)",
                          (endpoint, data))

    def subs(self) -> list[sqlite3.Row]:
        return self.conn.execute("SELECT * FROM push_subs").fetchall()

    def delete_sub(self, endpoint: str) -> None:
        self.conn.execute("DELETE FROM push_subs WHERE endpoint=?", (endpoint,))
