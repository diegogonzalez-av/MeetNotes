"""MeetNotes web app: upload/share audio, follow progress, read and download notes.

Listens on 127.0.0.1 only; Tailscale Serve publishes it over HTTPS inside your
private tailnet. Nothing is reachable from the public internet.
"""
from __future__ import annotations

import asyncio
import logging
import os
import sqlite3
import time
import uuid
from contextlib import asynccontextmanager

from fastapi import Body, FastAPI, File, Form, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, PlainTextResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles

from . import config
from .render import md_to_html
from .service import Service
from .textutil import AUDIO_EXTENSIONS

log = logging.getLogger("meetnotes")
STATIC = os.path.join(os.path.dirname(__file__), "static")
LANG_CHOICES = {"auto": None, "en": "en", "es": "es"}


def create_app(settings: config.Settings | None = None, enable_push: bool = True,
               run_worker: bool = True) -> FastAPI:
    s = settings or config.load()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        svc = Service(s)
        if enable_push:
            try:
                from .push import Push
                svc.push = Push(s.data_dir, svc.db, s.push_contact)
            except Exception:  # notifications are optional
                log.exception("Push notifications disabled")
        app.state.svc = svc
        task = asyncio.create_task(svc.worker()) if run_worker else None
        log.info("MeetNotes ready (whisper=%s, ollama=%s)", s.whisper_model, s.ollama_model)
        yield
        if task:
            task.cancel()

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    @app.middleware("http")
    async def guard(request: Request, call_next):
        if s.allowed_logins:  # header set by Tailscale Serve, can't be spoofed through it
            login = request.headers.get("tailscale-user-login", "").lower()
            if login not in s.allowed_logins:
                return PlainTextResponse("Forbidden", status_code=403)
        resp = await call_next(request)
        resp.headers["X-Content-Type-Options"] = "nosniff"
        resp.headers["Referrer-Policy"] = "no-referrer"
        if request.url.path.startswith("/api") or request.url.path == "/":
            resp.headers["Cache-Control"] = "no-store"
        return resp

    def svc(request: Request) -> Service:
        return request.app.state.svc

    def job_or_404(request: Request, job_id: int):
        job = svc(request).db.get(job_id)
        if job is None:
            raise HTTPException(404, "Not found (it may have been deleted).")
        return job

    def job_json(sv: Service, j) -> dict:
        now = time.time()
        folder = j["folder"] or ""
        return {
            "id": j["id"],
            "name": j["original_name"],
            "title": j["title"],
            "status": j["status"],
            "stage": j["stage"],
            "received_at": j["received_at"],
            "starts_in": max(0, round(j["not_before"] - now)) if j["status"] == "queued" else 0,
            "duration": j["duration"],
            "language": j["language"],
            "context": j["context"],
            "lang": j["forced_lang"] or "auto",
            "has_transcript": bool(j["has_transcript"]) and os.path.exists(
                os.path.join(folder, "transcript.txt")),
            "has_summary": os.path.exists(os.path.join(folder, "summary.md")),
            "error": j["error"],
            "took": (j["finished_at"] - j["started_at"]) if j["finished_at"] and j["started_at"] else None,
            "expires_at": sv.expires_at(j),
        }

    async def save_upload(sv: Service, up: UploadFile) -> tuple[str, str]:
        name = os.path.basename(up.filename or "recording")
        ext = os.path.splitext(name)[1].lower()
        mime = (up.content_type or "").lower()
        if not (mime.startswith("audio/") or ext in AUDIO_EXTENSIONS):
            raise HTTPException(415, f"{name} doesn't look like an audio file.")
        dest = os.path.join(sv.incoming, uuid.uuid4().hex + (ext or ".audio"))
        limit, size = s.max_upload_mb * 1048576, 0
        with open(dest, "wb") as f:
            while chunk := await up.read(1 << 20):
                size += len(chunk)
                if size > limit:
                    break
                f.write(chunk)
        if size == 0 or size > limit:
            os.remove(dest)
            raise HTTPException(413 if size else 400,
                                f"File too large (limit {s.max_upload_mb} MB)." if size else "Empty file.")
        return dest, name

    # ---------- pages ----------
    @app.get("/", include_in_schema=False)
    async def index():
        return FileResponse(os.path.join(STATIC, "index.html"))

    @app.get("/manifest.webmanifest", include_in_schema=False)
    async def manifest():
        return FileResponse(os.path.join(STATIC, "manifest.webmanifest"),
                            media_type="application/manifest+json")

    @app.get("/sw.js", include_in_schema=False)
    async def service_worker():
        return FileResponse(os.path.join(STATIC, "sw.js"), media_type="application/javascript",
                            headers={"Cache-Control": "no-cache"})

    app.mount("/static", StaticFiles(directory=STATIC), name="static")

    # ---------- API ----------
    @app.get("/api/config")
    async def get_config(request: Request):
        push = svc(request).push
        return {"app": "MeetNotes", "retention_days": s.retention_days,
                "share_delay": s.share_delay_s, "max_upload_mb": s.max_upload_mb,
                "vapid_public_key": push.public_key if push else None}

    @app.get("/api/jobs")
    async def list_jobs(request: Request):
        sv = svc(request)
        return [job_json(sv, j) for j in sv.db.all()]

    @app.get("/api/jobs/{job_id}")
    async def get_job(request: Request, job_id: int):
        sv = svc(request)
        j = job_or_404(request, job_id)
        data = job_json(sv, j)
        folder = j["folder"] or ""
        if data["has_summary"]:
            with open(os.path.join(folder, "summary.md"), encoding="utf-8") as f:
                data["summary_md"] = f.read()
            data["summary_html"] = md_to_html(data["summary_md"])
        if data["has_transcript"]:
            with open(os.path.join(folder, "transcript.txt"), encoding="utf-8") as f:
                data["transcript"] = f.read()
        return data

    @app.post("/api/upload")
    async def upload(request: Request, file: UploadFile = File(...), context: str = Form(""),
                     lang: str = Form("auto"), client_id: str = Form("")):
        sv = svc(request)
        client_id = client_id.strip()[:100] or None
        if client_id and (existing := sv.db.by_client_id(client_id)):
            return {"id": existing["id"]}  # retried upload: don't create a duplicate
        path, name = await save_upload(sv, file)
        try:
            jid = sv.db.add(name, path, context.strip()[:500], LANG_CHOICES.get(lang), 0, client_id)
        except sqlite3.IntegrityError:  # two simultaneous retries of the same upload
            os.remove(path)
            return {"id": sv.db.by_client_id(client_id)["id"]}
        sv.wake.set()
        return {"id": jid}

    @app.post("/share", include_in_schema=False)
    async def share_target(request: Request, audio: list[UploadFile] = File(default=[])):
        """Android share sheet -> installed web app -> here."""
        sv = svc(request)
        last = None
        for up in audio:
            try:
                path, name = await save_upload(sv, up)
            except HTTPException as e:
                log.info("Share rejected: %s", e.detail)
                continue
            last = sv.db.add(name, path, "", None, s.share_delay_s)
        sv.wake.set()
        return RedirectResponse(f"/#/m/{last}" if last else "/#/?share=failed", status_code=303)

    @app.patch("/api/jobs/{job_id}")
    async def edit_job(request: Request, job_id: int, body: dict = Body(...)):
        job_or_404(request, job_id)
        fields = {}
        if "context" in body:
            fields["context"] = str(body["context"]).strip()[:500]
        if "lang" in body:
            fields["forced_lang"] = LANG_CHOICES.get(str(body["lang"]))
        if not svc(request).db.edit_queued(job_id, **fields):
            raise HTTPException(409, "It has already started; it can't be changed now.")
        return {"ok": True}

    @app.post("/api/jobs/{job_id}/start")
    async def start_now(request: Request, job_id: int):
        sv = svc(request)
        if not sv.db.start_now(job_id):
            raise HTTPException(409, "It isn't waiting in the queue.")
        sv.wake.set()
        return {"ok": True}

    @app.post("/api/jobs/{job_id}/retry")
    async def retry(request: Request, job_id: int):
        sv = svc(request)
        if not sv.db.requeue(job_id):
            raise HTTPException(409, "Only failed jobs whose audio is still on the server can be retried.")
        sv.wake.set()
        return {"ok": True}

    @app.delete("/api/jobs/{job_id}")
    async def delete_job(request: Request, job_id: int):
        sv = svc(request)
        j = job_or_404(request, job_id)
        if j["status"] == "processing":
            raise HTTPException(409, "It's being processed; delete it when it finishes.")
        sv.delete_job_files(j)
        sv.db.delete(job_id)
        return {"ok": True}

    @app.get("/api/jobs/{job_id}/download/{kind}")
    async def download(request: Request, job_id: int, kind: str):
        sv = svc(request)
        j = job_or_404(request, job_id)
        files = {"summary": ("summary.md", "text/markdown"), "transcript": ("transcript.txt", "text/plain")}
        if kind not in files:
            raise HTTPException(404)
        fname, mime = files[kind]
        path = os.path.join(j["folder"] or "", fname)
        if not os.path.exists(path):
            raise HTTPException(404, "Not ready yet.")
        return FileResponse(path, media_type=f"{mime}; charset=utf-8",
                            filename=f"{sv.base_name(j)}_{fname}")

    @app.post("/api/push/subscribe")
    async def push_subscribe(request: Request, sub: dict = Body(...)):
        push = svc(request).push
        if not push:
            raise HTTPException(503, "Notifications are not available.")
        try:
            push.subscribe(sub)
        except ValueError as e:
            raise HTTPException(400, str(e)) from e
        return {"ok": True}

    return app


def main() -> None:
    import uvicorn
    logging.basicConfig(format="%(asctime)s %(levelname)s %(name)s: %(message)s", level=logging.INFO)
    logging.getLogger("httpx").setLevel(logging.WARNING)
    uvicorn.run(create_app(), host="0.0.0.0", port=8000, log_level="warning",
                proxy_headers=True, forwarded_allow_ips="*")


if __name__ == "__main__":
    main()
