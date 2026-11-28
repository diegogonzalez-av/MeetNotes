"""Unit tests for the dependency-free parts. Run: python -m unittest discover tests"""
import os
import sys
import unittest
from datetime import datetime

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app"))

from meetnotes.render import md_to_html, render_summary_md, render_transcript  # noqa: E402
from meetnotes.textutil import (  # noqa: E402
    chunk_texts, extract_json, fmt_duration, fmt_ts, normalise_summary, parse_caption, slugify,
)


class CaptionTests(unittest.TestCase):
    def test_language_prefixes(self):
        self.assertEqual(parse_caption("es"), ("es", ""))
        self.assertEqual(parse_caption("ES: reunión con Ana"), ("es", "reunión con Ana"))
        self.assertEqual(parse_caption("[english] budget call"), ("en", "budget call"))
        self.assertEqual(parse_caption("español - vecinos"), ("es", "vecinos"))
        self.assertEqual(parse_caption("en"), ("en", ""))

    def test_plain_context(self):
        self.assertEqual(parse_caption("Call with the builder"), (None, "Call with the builder"))
        self.assertEqual(parse_caption("Entrevista Juan"), (None, "Entrevista Juan"))
        self.assertEqual(parse_caption(None), (None, ""))
        self.assertEqual(parse_caption("enero planning"), (None, "enero planning"))


class FormatTests(unittest.TestCase):
    def test_times(self):
        self.assertEqual(fmt_ts(3725.9), "01:02:05")
        self.assertEqual(fmt_duration(3725), "1h 02m")
        self.assertEqual(fmt_duration(95), "1m 35s")
        self.assertEqual(fmt_duration(7), "7s")

    def test_slug(self):
        self.assertEqual(slugify("Reunión: Presupuesto 2027 ¡ya!"), "reunion-presupuesto-2027-ya")
        self.assertEqual(slugify("¿¿??"), "meeting")


class ChunkTests(unittest.TestCase):
    def test_chunks_keep_segments_whole(self):
        texts = ["one two three"] * 10  # 30 words
        chunks = chunk_texts(texts, 7)
        self.assertEqual(len(chunks), 5)
        self.assertTrue(all(len(c.split()) == 6 for c in chunks))
        self.assertEqual(sum(len(c.split()) for c in chunks), 30)

    def test_oversized_segment(self):
        self.assertEqual(chunk_texts(["a " * 20], 5), ["a " * 19 + "a"])


class JsonTests(unittest.TestCase):
    def test_extract(self):
        self.assertEqual(extract_json('{"a": 1}'), {"a": 1})
        self.assertEqual(extract_json('<think>x</think>Sure:\n```json\n{"a": 2}\n```'), {"a": 2})
        self.assertIsNone(extract_json("no json here"))

    def test_normalise(self):
        s = normalise_summary({
            "title": " T ",
            "key_points": "only one",
            "action_items": [{"task": "Send quote", "owner": "Ana"}, "Call bank", {"task": ""}],
        })
        self.assertEqual(s["title"], "T")
        self.assertEqual(s["key_points"], ["only one"])
        self.assertEqual(s["decisions"], [])
        self.assertEqual(s["action_items"], [
            {"task": "Send quote", "owner": "Ana", "due": ""},
            {"task": "Call bank", "owner": "", "due": ""},
        ])


class RenderTests(unittest.TestCase):
    def setUp(self):
        self.summary = normalise_summary({
            "title": "Obra de la cocina",
            "executive_summary": "Se acordó el presupuesto.",
            "decisions": ["Empezar en enero"],
            "action_items": [{"task": "Enviar planos", "owner": "Diego", "due": "viernes"}],
        })
        self.meta = {"title": "Obra de la cocina", "date": datetime(2026, 11, 28, 18, 5),
                     "duration": 1830, "language": "es", "original_name": "rec.ogg",
                     "engines": "test"}

    def test_spanish_headings(self):
        md = render_summary_md(self.meta, self.summary)
        self.assertIn("## Resumen ejecutivo", md)
        self.assertIn("- [ ] Enviar planos — **Diego** (fecha: viernes)", md)
        self.assertIn("## Preguntas abiertas\n\nNo se registró ninguna.", md)
        self.assertIn("Duración: 30m 30s", md)

    def test_english_headings(self):
        md = render_summary_md({**self.meta, "language": "en"}, self.summary)
        self.assertIn("## Action items", md)

    def test_transcript(self):
        txt = render_transcript(self.meta, [(0, 2, " Hola "), (65, 70, "  "), (75.5, 80, "Adiós")])
        self.assertIn("[00:00:00] Hola\n[00:01:15] Adiós\n", txt)

    def test_md_to_html(self):
        html = md_to_html(render_summary_md(self.meta, self.summary) + "\n- <script>x</script>")
        self.assertIn("<h2>Obra de la cocina</h2>", html)
        self.assertIn('<li class="task"><span class="box"></span>Enviar planos — <strong>Diego</strong>', html)
        self.assertIn("&lt;script&gt;", html)
        self.assertNotIn("<script>", html)


if __name__ == "__main__":
    unittest.main()
