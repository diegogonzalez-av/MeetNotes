"""Web Push notifications ("your notes are ready").

The payload is encrypted end to end (RFC 8291), so the browser's push service
only relays ciphertext. It never contains meeting content anyway: only a
generic message and a link.
"""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import os

from .db import JobDB

log = logging.getLogger(__name__)


class Push:
    def __init__(self, data_dir: str, db: JobDB, contact: str):
        from cryptography.hazmat.primitives import serialization
        from py_vapid import Vapid

        self.db = db
        self.contact = contact
        self.key_path = os.path.join(data_dir, "vapid_private.pem")
        if not os.path.exists(self.key_path):
            v = Vapid()
            v.generate_keys()
            v.save_key(self.key_path)
        vapid = Vapid.from_file(self.key_path)
        raw = vapid.public_key.public_bytes(serialization.Encoding.X962,
                                            serialization.PublicFormat.UncompressedPoint)
        self.public_key = base64.urlsafe_b64encode(raw).rstrip(b"=").decode()

    def subscribe(self, sub: dict) -> None:
        endpoint = sub.get("endpoint")
        if not endpoint or "keys" not in sub:
            raise ValueError("Invalid subscription")
        self.db.add_sub(endpoint, json.dumps(sub))

    async def notify(self, title: str, body: str, url: str) -> None:
        payload = json.dumps({"title": title, "body": body, "url": url})
        for row in self.db.subs():
            gone = await asyncio.to_thread(self._send, json.loads(row["data"]), payload)
            if gone:
                self.db.delete_sub(row["endpoint"])

    def _send(self, sub: dict, payload: str) -> bool:
        """Returns True when the subscription no longer exists."""
        from pywebpush import WebPushException, webpush
        try:
            webpush(subscription_info=sub, data=payload, vapid_private_key=self.key_path,
                    vapid_claims={"sub": self.contact}, ttl=24 * 3600)
        except WebPushException as e:
            status = getattr(e.response, "status_code", None)
            log.info("Push failed (%s): %s", status, e)
            return status in (404, 410)
        except Exception as e:  # never let a notification break a job
            log.info("Push failed: %s", e)
        return False
