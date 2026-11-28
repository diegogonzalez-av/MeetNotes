"""Settings, read once from environment variables (see .env.example)."""
from __future__ import annotations

import os
from dataclasses import dataclass


def _str(name: str, default: str = "") -> str:
    return os.environ.get(name, default).strip()


def _int(name: str, default: int) -> int:
    value = _str(name)
    return int(value) if value else default


@dataclass(frozen=True)
class Settings:
    data_dir: str
    tz: str
    retention_days: int
    max_upload_mb: int
    share_delay_s: int
    allowed_logins: frozenset[str]
    whisper_model: str
    whisper_beam_size: int
    whisper_threads: int
    ollama_url: str
    ollama_model: str
    ollama_num_ctx: int
    single_pass_words: int
    chunk_words: int
    push_contact: str


def load() -> Settings:
    logins = _str("ALLOWED_LOGINS").replace(" ", "")
    s = Settings(
        data_dir=_str("DATA_DIR", "/data"),
        tz=_str("TZ", "Europe/London"),
        retention_days=_int("RETENTION_DAYS", 7),
        max_upload_mb=_int("MAX_UPLOAD_MB", 500),
        share_delay_s=_int("SHARE_DELAY_SECONDS", 0),
        allowed_logins=frozenset(x.lower() for x in logins.split(",") if x),
        whisper_model=_str("WHISPER_MODEL", "large-v3-turbo"),
        whisper_beam_size=_int("WHISPER_BEAM_SIZE", 1),
        whisper_threads=_int("WHISPER_THREADS", 0),
        ollama_url=_str("OLLAMA_URL", "http://ollama:11434").rstrip("/"),
        ollama_model=_str("OLLAMA_MODEL", "qwen3:4b"),
        ollama_num_ctx=_int("OLLAMA_NUM_CTX", 16384),
        single_pass_words=_int("SINGLE_PASS_WORDS", 6000),
        chunk_words=_int("CHUNK_WORDS", 3000),
        push_contact=_str("PUSH_CONTACT", "mailto:meetnotes@example.invalid"),
    )
    return s
