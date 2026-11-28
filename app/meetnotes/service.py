"""The processing side: queue worker, retention clean-up, file layout."""
from __future__ import annotations

import asyncio
import logging
import os
import shutil
import time
from datetime import datetime
from zoneinfo import ZoneInfo

from . import config
from .db import JobDB
from .render import render_summary_md, render_transcript, title_of
from .summarize import dumps, make_llm, summarise
from .textutil import LANGS, fmt_duration, slugify
from .transcribe import transcribe_local

log = logging.getLogger("meetnotes")


class Service:
    def __init__(self, s: config.Settings, push=None):
        self.s = s
        self.tz = ZoneInfo(s.tz)
        self.incoming = os.path.join(s.data_dir, "incoming")
        self.results = os.path.join(s.data_dir, "results")
        os.makedirs(self.incoming, exist_ok=True)
        os.makedirs(self.results, exist_ok=True)
        self.db = JobDB(os.path.join(s.data_dir, "jobs.sqlite3"))
        self.push = push
        self.wake = asyncio.Event()

    # ---------- helpers ----------
    def local_time(self, ts: float) -> datetime:
        return datetime.fromtimestamp(ts, self.tz)

    def base_name(self, job) -> str:
        title = job["title"] or os.path.splitext(job["original_name"])[0]
        return f"{self.local_time(job['received_at']):%Y-%m-%d_%H%M}_{slugify(title)}"

    def expires_at(self, job) -> float | None:
        if job["status"] in ("done", "failed") and job["finished_at"]:
            return job["finished_at"] + self.s.retention_days * 86400
        return None

    def delete_job_files(self, job) -> None:
        if job["audio_path"] and os.path.exists(job["audio_path"]):
            os.remove(job["audio_path"])
        if job["folder"] and os.path.isdir(job["folder"]):
            shutil.rmtree(job["folder"], ignore_errors=True)

    def purge_expired(self) -> None:
        """Everything (audio, transcript, minutes, the job itself) goes after N days."""
        for job in self.db.expired(self.s.retention_days * 86400):
            self.delete_job_files(job)
            self.db.delete(job["id"])
            log.info("Retention: deleted job #%s", job["id"])

    # ---------- worker ----------
    async def worker(self) -> None:
        n = self.db.requeue_interrupted()
        if n:
            log.info("Re-queued %d interrupted job(s)", n)
        while True:
            self.wake.clear()
            self.purge_expired()
            job = self.db.next_ready()
            if job is None:
                wait = self.db.seconds_to_next()
                timeout = 3600 if wait is None else min(wait + 0.5, 3600)
                try:
                    await asyncio.wait_for(self.wake.wait(), timeout=timeout)
                except asyncio.TimeoutError:
                    pass
                continue
            await self.process(job)

    async def process(self, job) -> None:
        jid = job["id"]
        started = time.time()
        self.db.update(jid, status="processing", started_at=started, stage="", error=None)

        def stage(text: str) -> None:
            self.db.update(jid, stage=text)

        async def stage_async(text: str) -> None:
            stage(text)

        folder = job["folder"] or os.path.join(self.results, f"job-{jid}")
        os.makedirs(folder, exist_ok=True)
        self.db.update(jid, folder=folder)
        try:
            forced = job["forced_lang"]
            stage("Transcribing")
            tr = await asyncio.to_thread(transcribe_local, job["audio_path"], self.s, forced)
            texts = [t for _, _, t in tr["segments"] if t.strip()]
            if not texts:
                raise RuntimeError("No speech was found in the recording.")
            lang = tr["language"]

            meta = {
                "title": os.path.splitext(job["original_name"])[0],
                "date": self.local_time(job["received_at"]),
                "duration": tr["duration"],
                "language": lang,
                "original_name": job["original_name"],
                "engines": tr["engine"],
            }
            # The transcript is available before the minutes are written.
            self._write(folder, "transcript.txt", render_transcript(meta, tr["segments"]))
            self.db.update(jid, has_transcript=1, language=lang, duration=tr["duration"])

            llm = make_llm(self.s)
            stage(f"Summarising ({LANGS[lang]})")
            summary = await summarise(llm, texts, lang, job["context"], self.s, stage_async)

            meta["title"] = title_of(summary, lang)
            meta["engines"] = f"{tr['engine']} + {llm.label}"
            self._write(folder, "transcript.txt", render_transcript(meta, tr["segments"]))
            self._write(folder, "summary.md", render_summary_md(meta, summary))
            self._write(folder, "summary.json", dumps(summary))

            # The audio only lives on your phone: delete the server copy now.
            if job["audio_path"] and os.path.exists(job["audio_path"]):
                os.remove(job["audio_path"])
            took = time.time() - started
            self.db.update(jid, status="done", finished_at=time.time(), title=meta["title"],
                           audio_path=None, stage=f"Done in {fmt_duration(took)}")
            log.info("Job #%s done in %s", jid, fmt_duration(took))
            await self._notify("Your notes are ready", "Tap to open MeetNotes.", jid)
        except Exception as e:  # keep the worker alive whatever happens
            log.exception("Job %s failed", jid)
            self.db.update(jid, status="failed", finished_at=time.time(),
                           error=f"{type(e).__name__}: {e}"[:1000], stage="Failed")
            await self._notify("A recording failed", "Open MeetNotes to retry it.", jid)

    @staticmethod
    def _write(folder: str, name: str, content: str) -> None:
        with open(os.path.join(folder, name), "w", encoding="utf-8") as f:
            f.write(content)

    async def _notify(self, title: str, body: str, jid: int) -> None:
        if self.push:
            await self.push.notify(title, body, f"/#/m/{jid}")
