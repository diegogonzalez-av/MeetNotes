"""Speech to text with faster-whisper, on the server. Nothing leaves it."""
from __future__ import annotations

import logging

from .config import Settings
from .textutil import LANGS

log = logging.getLogger(__name__)

_model = None


def _whisper(settings: Settings):
    global _model
    if _model is None:
        from faster_whisper import WhisperModel  # heavy import, only when needed
        log.info("Loading Whisper model %s (first run downloads it)…", settings.whisper_model)
        _model = WhisperModel(settings.whisper_model, device="cpu", compute_type="int8",
                              cpu_threads=settings.whisper_threads)
    return _model


def transcribe_local(path: str, settings: Settings, forced_lang: str | None) -> dict:
    """Blocking: run it in a worker thread. Returns language, duration, segments."""
    model = _whisper(settings)
    opts = dict(
        beam_size=settings.whisper_beam_size,
        vad_filter=True,                    # skip silences: faster, fewer hallucinations
        condition_on_previous_text=False,   # avoids repetition loops on long recordings
    )
    segments, info = model.transcribe(path, language=forced_lang, **opts)
    lang = forced_lang or info.language
    if lang not in LANGS:
        # Detection picked a third language: choose the likelier of English/Spanish.
        probs = dict(info.all_language_probs or [])
        lang = max(LANGS, key=lambda code: probs.get(code, 0.0))
        log.info("Detected %s; re-running as %s", info.language, lang)
        segments, info = model.transcribe(path, language=lang, **opts)

    out = [(s.start, s.end, s.text) for s in segments]  # decoding happens here
    return {"language": lang, "duration": info.duration, "segments": out,
            "engine": f"faster-whisper {settings.whisper_model}"}
