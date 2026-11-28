"""Download the Whisper model ahead of the first job (used by install.sh)."""
from __future__ import annotations

import logging

from . import config
from .transcribe import _whisper

if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    s = config.load()
    if s.transcribe_backend == "local":
        _whisper(s)
        print(f"Whisper model {s.whisper_model} is ready.")
    else:
        print("Transcription uses Groq; nothing to download.")
