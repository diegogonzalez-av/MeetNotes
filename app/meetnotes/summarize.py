"""Transcript to structured minutes with Ollama, on the server.

Long transcripts are summarised in parts first ("map"), then the notes are
combined into the final minutes ("reduce"), so nothing is silently cut off
by the model's context window.
"""
from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import Awaitable, Callable

import httpx

from .config import Settings
from .textutil import LANGS, chunk_texts, extract_json, normalise_summary, strip_think, word_count

log = logging.getLogger(__name__)

SCHEMA = {
    "type": "object",
    "properties": {
        "title": {"type": "string"},
        "executive_summary": {"type": "string"},
        "key_points": {"type": "array", "items": {"type": "string"}},
        "decisions": {"type": "array", "items": {"type": "string"}},
        "action_items": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {"task": {"type": "string"}, "owner": {"type": "string"},
                               "due": {"type": "string"}},
                "required": ["task", "owner", "due"],
            },
        },
        "open_questions": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["title", "executive_summary", "key_points", "decisions",
                 "action_items", "open_questions"],
}

SYSTEM = (
    "You are an expert minute-taker. Use only information present in the material you are "
    "given. Never invent names, numbers, dates, decisions or tasks. The transcript comes from "
    "automatic speech recognition, so it may contain recognition errors, and speakers are not "
    "labelled."
)

MAP_PROMPT = """This is part {i} of {n} of a meeting transcript.{context}

Write thorough notes on this part as bullet points covering: topics discussed, important facts and figures, decisions, action items (with owner and deadline when they are stated) and open questions. {lang_rule}

Transcript part {i}/{n}:
\"\"\"
{text}
\"\"\""""

FINAL_PROMPT = """Below is {source}.{context}

Write the meeting minutes as a JSON object with these fields:
- "title": a short descriptive title (at most 10 words)
- "executive_summary": 3 to 5 sentences giving the big picture: what the meeting was for, the main conclusion or outcome, and what happens next. Write it for someone who will read nothing else. No lists, no detail.
- "key_points": the specific topics, facts, figures, names and options that were discussed, one short bullet each (at most 15 words). Use concrete details. Do NOT repeat or paraphrase sentences from the executive summary.
- "decisions": only things that were actually agreed or decided (empty list if none). Don't repeat them in key_points.
- "action_items": list of objects with "task", "owner" and "due"; use "" when the owner or due date is not stated
- "open_questions": questions or issues left unresolved (empty list if none)

Every section must add information that is not already in another section. {lang_rule} Only name an owner when the transcript makes it clear who will do the task.

{material}"""


def _lang_rule(lang: str) -> str:
    return (f"Write everything in {LANGS[lang]}, even where parts of the transcript are "
            f"in another language.")


def _context(context: str) -> str:
    return f"\nContext from the person who recorded it: {context}" if context else ""


class OllamaLLM:
    def __init__(self, s: Settings):
        self.s = s
        self.label = f"Ollama {s.ollama_model}"
        self._think_supported = True

    async def generate(self, prompt: str, json_mode: bool) -> str:
        body = {
            "model": self.s.ollama_model,
            "messages": [{"role": "system", "content": SYSTEM},
                         {"role": "user", "content": prompt}],
            "stream": False,
            "options": {"num_ctx": self.s.ollama_num_ctx, "temperature": 0.2},
        }
        if json_mode:
            body["format"] = SCHEMA
        if self._think_supported:
            body["think"] = False  # reasoning models (qwen3…): answer directly
        timeout = httpx.Timeout(4 * 3600, connect=30)  # CPU inference is slow; that's fine
        async with httpx.AsyncClient(timeout=timeout) as client:
            r = await client.post(f"{self.s.ollama_url}/api/chat", json=body)
            if r.status_code == 400 and "think" in r.text and self._think_supported:
                self._think_supported = False  # model without a thinking switch
                return await self.generate(prompt, json_mode)
            r.raise_for_status()
        return strip_think(r.json()["message"]["content"])


def make_llm(s: Settings):
    return OllamaLLM(s)


async def summarise(llm, texts: list[str], lang: str, context: str, s: Settings,
                    progress: Callable[[str], Awaitable[None]]) -> dict:
    full = " ".join(t.strip() for t in texts)
    rule, ctx = _lang_rule(lang), _context(context)

    if word_count(full) <= s.single_pass_words:
        source = "the full transcript of a meeting"
        material = f'Transcript:\n"""\n{full}\n"""'
    else:
        chunks = chunk_texts(texts, s.chunk_words)
        notes = []
        for i, chunk in enumerate(chunks, 1):
            await progress(f"🧠 Summarising part {i}/{len(chunks)}…")
            prompt = MAP_PROMPT.format(i=i, n=len(chunks), context=ctx, lang_rule=rule, text=chunk)
            notes.append(f"Notes on part {i}/{len(chunks)}:\n{await llm.generate(prompt, False)}")
        await progress("🧠 Writing the final minutes…")
        source = "a set of notes taken on consecutive parts of one meeting"
        material = "\n\n".join(notes)

    prompt = FINAL_PROMPT.format(source=source, context=ctx, lang_rule=rule, material=material)
    raw = await llm.generate(prompt, True)
    data = extract_json(raw)
    if data is None:
        log.warning("Model returned invalid JSON, retrying once")
        raw = await llm.generate(prompt + "\n\nReturn only valid JSON, nothing else.", True)
        data = extract_json(raw)
    if data is None:  # last resort: keep the text rather than lose the work
        data = {"executive_summary": raw}
    return normalise_summary(data)


def dumps(summary: dict) -> str:
    return json.dumps(summary, ensure_ascii=False, indent=2)
