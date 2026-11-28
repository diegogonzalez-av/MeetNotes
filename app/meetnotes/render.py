"""Turn a transcript and a summary into the files and message sent back."""
from __future__ import annotations

import html
import re

from .textutil import fmt_duration, fmt_ts

HEADINGS = {
    "en": {
        "summary": "Executive summary",
        "key_points": "Key points",
        "decisions": "Decisions",
        "actions": "Action items",
        "questions": "Open questions",
        "details": "Details",
        "date": "Date",
        "duration": "Duration",
        "language": "Language",
        "file": "Audio file",
        "processed": "Processed with",
        "none": "None recorded.",
        "owner_tbc": "owner not stated",
        "due": "due",
        "untitled": "Meeting notes",
        "lang_name": "English",
        "transcript": "Transcript",
        "note": "Automatic transcript: expect some recognition errors. Speakers are not labelled.",
    },
    "es": {
        "summary": "Resumen ejecutivo",
        "key_points": "Puntos clave",
        "decisions": "Decisiones",
        "actions": "Tareas",
        "questions": "Preguntas abiertas",
        "details": "Detalles",
        "date": "Fecha",
        "duration": "Duración",
        "language": "Idioma",
        "file": "Archivo de audio",
        "processed": "Procesado con",
        "none": "No se registró ninguna.",
        "owner_tbc": "responsable sin indicar",
        "due": "fecha",
        "untitled": "Notas de reunión",
        "lang_name": "Español",
        "transcript": "Transcripción",
        "note": "Transcripción automática: puede contener errores. No se identifican los hablantes.",
    },
}


def _h(lang: str) -> dict:
    return HEADINGS.get(lang, HEADINGS["en"])


def title_of(summary: dict, lang: str) -> str:
    return summary.get("title") or _h(lang)["untitled"]


def render_transcript(meta: dict, segments: list[tuple[float, float, str]]) -> str:
    h = _h(meta["language"])
    lines = [
        f"{h['transcript']}: {meta['title']}",
        f"{h['date']}: {meta['date']:%Y-%m-%d %H:%M}  |  {h['duration']}: {fmt_duration(meta['duration'])}"
        f"  |  {h['language']}: {h['lang_name']}",
        h["note"],
        "",
    ]
    for start, _end, text in segments:
        text = text.strip()
        if text:
            lines.append(f"[{fmt_ts(start)}] {text}")
    return "\n".join(lines) + "\n"


def _action_line(a: dict, h: dict) -> str:
    owner = a["owner"] or h["owner_tbc"]
    line = f"- [ ] {a['task']} — **{owner}**"
    if a["due"]:
        line += f" ({h['due']}: {a['due']})"
    return line


def render_summary_md(meta: dict, summary: dict) -> str:
    h = _h(meta["language"])
    out = [f"# {meta['title']}", ""]
    out += [f"## {h['summary']}", "", summary["executive_summary"] or h["none"], ""]

    def section(key: str, items: list[str]) -> None:
        out.extend([f"## {h[key]}", ""])
        out.extend(f"- {i}" for i in items) if items else out.append(h["none"])
        out.append("")

    section("key_points", summary["key_points"])
    section("decisions", summary["decisions"])
    out += [f"## {h['actions']}", ""]
    if summary["action_items"]:
        out += [_action_line(a, h) for a in summary["action_items"]]
    else:
        out.append(h["none"])
    out.append("")
    section("questions", summary["open_questions"])
    out += [
        f"## {h['details']}",
        "",
        f"- {h['date']}: {meta['date']:%Y-%m-%d %H:%M}",
        f"- {h['duration']}: {fmt_duration(meta['duration'])}",
        f"- {h['language']}: {h['lang_name']}",
        f"- {h['file']}: {meta['original_name']}",
        f"- {h['processed']}: {meta['engines']}",
        "",
    ]
    return "\n".join(out)


def _inline(text: str) -> str:
    text = html.escape(text)
    return re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)


def md_to_html(md: str) -> str:
    """Minimal Markdown to HTML for the minutes this app writes
    (headings, bullet lists, task boxes, bold, paragraphs)."""
    out: list[str] = []
    in_list = False
    for line in md.splitlines():
        if line.startswith("- "):
            if not in_list:
                out.append("<ul>")
                in_list = True
            item = line[2:]
            if item.startswith("[ ] "):
                out.append(f'<li class="task"><span class="box"></span>{_inline(item[4:])}</li>')
            else:
                out.append(f"<li>{_inline(item)}</li>")
            continue
        if in_list:
            out.append("</ul>")
            in_list = False
        if line.startswith("## "):
            out.append(f"<h3>{_inline(line[3:])}</h3>")
        elif line.startswith("# "):
            out.append(f"<h2>{_inline(line[2:])}</h2>")
        elif line.strip():
            out.append(f"<p>{_inline(line)}</p>")
    if in_list:
        out.append("</ul>")
    return "\n".join(out)
