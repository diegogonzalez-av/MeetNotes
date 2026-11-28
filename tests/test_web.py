"""API tests with fake transcription/summary. Needs: pip install -r app/requirements.txt
(faster-whisper is not imported). Run: python -m unittest discover tests"""
import asyncio
import json
import os
import sys
import tempfile
import time
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app"))

try:
    from fastapi.testclient import TestClient
except ImportError:  # pragma: no cover
    TestClient = None


class FakeLLM:
    label = "fake-llm"

    async def generate(self, prompt, json_mode):
        if json_mode:
            return json.dumps({"title": "Kitchen works", "executive_summary": "We agreed the budget.",
                               "key_points": ["Timing"], "decisions": ["Start in January"],
                               "action_items": [{"task": "Send plans", "owner": "Diego", "due": ""}],
                               "open_questions": []})
        return "- note"


@unittest.skipIf(TestClient is None, "fastapi not installed")
class WebTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        os.environ.update(DATA_DIR=self.tmp, SHARE_DELAY_SECONDS="60", RETENTION_DAYS="7",
                          ALLOWED_LOGINS="")
        from meetnotes import config, service, web
        self.service = service
        service.transcribe_local = lambda path, s, forced: {
            "language": forced or "en", "duration": 1800.0, "engine": "fake-whisper",
            "segments": [(i * 10.0, i * 10 + 9.0, f"sentence {i} about the kitchen") for i in range(30)]}
        service.make_llm = lambda s: FakeLLM()
        self.app = web.create_app(config.load(), enable_push=True, run_worker=False)

    def run_next(self, client):
        svc = client.app.state.svc
        job = svc.db.next_ready()
        self.assertIsNotNone(job)
        client.portal.call(svc.process, job)

    def test_upload_process_download_delete(self):
        with TestClient(self.app) as c:
            self.assertIn("vapid_public_key", c.get("/api/config").json())
            self.assertIsNotNone(c.get("/api/config").json()["vapid_public_key"])
            r = c.post("/api/upload", files={"file": ("rec.ogg", b"OggS fake", "audio/ogg")},
                       data={"context": "builder", "lang": "es"})
            self.assertEqual(r.status_code, 200, r.text)
            jid = r.json()["id"]
            svc = c.app.state.svc
            audio = svc.db.get(jid)["audio_path"]
            self.assertTrue(os.path.exists(audio))
            self.run_next(c)
            j = c.get(f"/api/jobs/{jid}").json()
            self.assertEqual(j["status"], "done", j)
            self.assertEqual(j["language"], "es")
            self.assertEqual(j["title"], "Kitchen works")
            self.assertIn("<h3>Resumen ejecutivo</h3>", j["summary_html"])
            self.assertIn("## Resumen ejecutivo", j["summary_md"])
            self.assertIn("[00:00:10] sentence 1", j["transcript"])
            self.assertFalse(os.path.exists(audio), "audio must be deleted after processing")
            self.assertIsNotNone(j["expires_at"])
            d = c.get(f"/api/jobs/{jid}/download/summary")
            self.assertEqual(d.status_code, 200)
            self.assertIn("kitchen-works_summary.md", d.headers["content-disposition"])
            self.assertEqual(c.delete(f"/api/jobs/{jid}").status_code, 200)
            self.assertEqual(c.get(f"/api/jobs/{jid}").status_code, 404)
            self.assertEqual(os.listdir(svc.results), [])

    def test_share_target_waits_and_can_be_edited(self):
        with TestClient(self.app) as c:
            r = c.post("/share", files={"audio": ("Rec 1.m4a", b"x" * 10, "audio/mp4")},
                       data={"title": "", "text": ""}, follow_redirects=False)
            self.assertEqual(r.status_code, 303)
            jid = int(r.headers["location"].rsplit("/", 1)[1])
            svc = c.app.state.svc
            self.assertIsNone(svc.db.next_ready(), "shared jobs wait for the edit window")
            self.assertGreater(c.get(f"/api/jobs/{jid}").json()["starts_in"], 50)
            r = c.patch(f"/api/jobs/{jid}", json={"context": "Ana", "lang": "en"})
            self.assertEqual(r.status_code, 200)
            j = c.get(f"/api/jobs/{jid}").json()
            self.assertEqual((j["context"], j["lang"]), ("Ana", "en"))
            c.post(f"/api/jobs/{jid}/start")
            self.assertEqual(svc.db.next_ready()["id"], jid)

    def test_app_upload_is_idempotent(self):
        with TestClient(self.app) as c:
            f = {"file": ("audio.ogg", b"OggS", "audio/ogg")}
            a = c.post("/api/upload", files=f, data={"client_id": "abc-1"}).json()["id"]
            b = c.post("/api/upload", files=f, data={"client_id": "abc-1"}).json()["id"]
            d = c.post("/api/upload", files=f, data={"client_id": "abc-2"}).json()["id"]
            self.assertEqual(a, b)
            self.assertNotEqual(a, d)
            self.assertEqual(len(c.get("/api/jobs").json()), 2)
            self.assertEqual(len(os.listdir(c.app.state.svc.incoming)), 2)

    def test_rejects_non_audio(self):
        with TestClient(self.app) as c:
            r = c.post("/api/upload", files={"file": ("notes.pdf", b"%PDF", "application/pdf")})
            self.assertEqual(r.status_code, 415)
            r = c.post("/share", files={"audio": ("x.pdf", b"%PDF", "application/pdf")}, follow_redirects=False)
            self.assertIn("share=failed", r.headers["location"])

    def test_failure_retry_and_retention(self):
        with TestClient(self.app) as c:
            svc = c.app.state.svc
            self.service.transcribe_local = lambda *a: (_ for _ in ()).throw(RuntimeError("boom"))
            jid = c.post("/api/upload", files={"file": ("a.ogg", b"x", "audio/ogg")}).json()["id"]
            self.run_next(c)
            j = c.get(f"/api/jobs/{jid}").json()
            self.assertEqual(j["status"], "failed")
            self.assertIn("boom", j["error"])
            audio = svc.db.get(jid)["audio_path"]
            self.assertTrue(os.path.exists(audio), "failed audio is kept for retry")
            self.assertEqual(c.post(f"/api/jobs/{jid}/retry").status_code, 200)
            self.assertEqual(svc.db.next_ready()["id"], jid)
            # Retention: done job older than 7 days disappears with its files
            svc.db.update(jid, status="failed", finished_at=time.time() - 8 * 86400)
            svc.purge_expired()
            self.assertIsNone(svc.db.get(jid))
            self.assertFalse(os.path.exists(audio))

    def test_tailscale_login_lock(self):
        os.environ["ALLOWED_LOGINS"] = "me@example.com"
        from meetnotes import config, web
        app = web.create_app(config.load(), enable_push=False, run_worker=False)
        with TestClient(app) as c:
            self.assertEqual(c.get("/api/jobs").status_code, 403)
            self.assertEqual(c.get("/api/jobs", headers={"Tailscale-User-Login": "Me@example.com"}).status_code, 200)

    def test_static(self):
        with TestClient(self.app) as c:
            self.assertEqual(c.get("/").status_code, 200)
            m = c.get("/manifest.webmanifest")
            self.assertEqual(m.json()["share_target"]["action"], "/share")
            self.assertEqual(c.get("/sw.js").status_code, 200)
            self.assertEqual(c.get("/static/icon-512.png").status_code, 200)


if __name__ == "__main__":
    unittest.main()
