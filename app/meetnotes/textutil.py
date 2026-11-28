"""Small pure helpers (no third-party imports, so they are easy to test)."""
from __future__ import annotations

import json
import re
import unicodedata

# The two languages MeetNotes works in.
LANGS = {"en": "English", "es": "Spanish"}

_LANG_WORDS = {
    "en": "en", "eng": "en", "english": "en", "ingles": "en", "inglés": "en",
    "es": "es", "esp": "es", "spa": "es", "spanish": "es", "espanol": "es",
    "español": "es", "castellano": "es",
}

# Groq returns the language as a full English name.
LANG_NAMES_TO_CODE = {"english": "en", "spanish": "es"}

AUDIO_EXTENSIONS = {
    ".ogg", ".oga", ".opus", ".m4a", ".mp4", ".aac", ".mp3", ".wav",
    ".flac", ".amr", ".3gp", ".webm", ".wma",
}


def parse_caption(caption: str | None) -> tuple[str | None, str]:
    """Split a caption into (forced language code or None, free-text context).

    "es", "ES: reunión con Ana", "[english] budget call" force a language;
    anything else is passed to the summary as context.
    """
    if not caption:
        return None, ""
    text = caption.strip()
    m = re.match(r"^\[?([^\W\d_]+)\]?(?:\s*[:\-–—]\s*|\s+|$)(.*)$", text, re.S)
    if m and m.group(1).lower() in _LANG_WORDS:
        return _LANG_WORDS[m.group(1).lower()], m.group(2).strip()
    return None, text


def fmt_ts(seconds: float) -> str:
    s = int(seconds)
    return f"{s // 3600:02d}:{s % 3600 // 60:02d}:{s % 60:02d}"


def fmt_duration(seconds: float) -> str:
    s = int(round(seconds))
    h, m, sec = s // 3600, s % 3600 // 60, s % 60
    if h:
        return f"{h}h {m:02d}m"
    if m:
        return f"{m}m {sec:02d}s"
    return f"{sec}s"


def slugify(text: str, maxlen: int = 50) -> str:
    text = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode()
    text = re.sub(r"[^A-Za-z0-9]+", "-", text).strip("-").lower()
    return text[:maxlen].rstrip("-") or "meeting"


def word_count(text: str) -> int:
    return len(text.split())


def chunk_texts(texts: list[str], size: int) -> list[str]:
    """Group consecutive pieces of text into chunks of roughly `size` words,
    never splitting a piece (a Whisper segment) in two."""
    chunks: list[str] = []
    current: list[str] = []
    count = 0
    for t in texts:
        n = word_count(t)
        if current and count + n > size:
            chunks.append(" ".join(current))
            current, count = [], 0
        current.append(t.strip())
        count += n
    if current:
        chunks.append(" ".join(current))
    return chunks


def strip_think(text: str) -> str:
    """Remove <think>...</think> blocks some reasoning models emit."""
    return re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()


def extract_json(text: str) -> dict | None:
    """Parse a JSON object from model output, tolerating code fences or chatter."""
    text = strip_think(text)
    for candidate in (text, text[text.find("{"): text.rfind("}") + 1]):
        if not candidate:
            continue
        try:
            value = json.loads(candidate)
        except (json.JSONDecodeError, ValueError):
            continue
        if isinstance(value, dict):
            return value
    return None


def _str_list(value) -> list[str]:
    if isinstance(value, str):
        value = [value]
    if not isinstance(value, list):
        return []
    out = []
    for v in value:
        if isinstance(v, dict):
            v = "; ".join(str(x) for x in v.values() if x)
        v = str(v).strip()
        if v:
            out.append(v)
    return out


def normalise_summary(d: dict) -> dict:
    """Coerce whatever the model returned into the expected shape."""
    actions = []
    raw_actions = d.get("action_items") or []
    if isinstance(raw_actions, (str, dict)):
        raw_actions = [raw_actions]
    for a in raw_actions:
        if isinstance(a, dict):
            task = str(a.get("task") or a.get("action") or a.get("description") or "").strip()
            owner = str(a.get("owner") or a.get("responsible") or "").strip()
            due = str(a.get("due") or a.get("deadline") or "").strip()
        else:
            task, owner, due = str(a).strip(), "", ""
        if task:
            actions.append({"task": task, "owner": owner, "due": due})
    return {
        "title": str(d.get("title") or "").strip(),
        "executive_summary": str(d.get("executive_summary") or "").strip(),
        "key_points": _str_list(d.get("key_points")),
        "decisions": _str_list(d.get("decisions")),
        "action_items": actions,
        "open_questions": _str_list(d.get("open_questions")),
    }
