"""Regression tests for the local OCRia + Mirage RAG extraction path."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from knowledge_hub import app as knowledge_hub


class FakeMirage:
    def describe_bytes(self, image_bytes):
        assert image_bytes == b"image-bytes"
        return {
            "ok": True,
            "reasoning": "A desk with a notebook",
            "objects": [{"label": "notebook"}],
            "relations": [{"subject": "notebook", "relation": "on", "object": "desk"}],
        }


class MirageRagTests(unittest.TestCase):
    def test_visual_context_formats_structured_local_mirage_output(self):
        with patch(
            "intelligence.mirage_engine.get_mirage_engine",
            return_value=FakeMirage(),
        ):
            result = knowledge_hub._mirage_visual_context(b"image-bytes", "scan.png")

        self.assertIn("MIRAGE VISUAL ANALYSIS", result)
        self.assertIn("A desk with a notebook", result)
        self.assertIn("notebook", result)
        self.assertIn('"relation":"on"', result)

    def test_mirage_failure_does_not_break_ocr_rag(self):
        class BrokenMirage:
            def describe_bytes(self, image_bytes):
                raise RuntimeError("model unavailable")

        with patch(
            "intelligence.mirage_engine.get_mirage_engine",
            return_value=BrokenMirage(),
        ):
            self.assertEqual(
                knowledge_hub._mirage_visual_context(b"image-bytes", "scan.png"),
                "",
            )

    def test_image_ingestion_combines_ocria_and_mirage(self):
        with tempfile.TemporaryDirectory() as directory:
            image = Path(directory) / "scan.png"
            image.write_bytes(b"image-bytes")
            with patch.object(knowledge_hub, "_ocria_extract", return_value="OCRIA: printed title"), \
                 patch.object(knowledge_hub, "_mirage_visual_context", return_value="MIRAGE: notebook on desk"):
                result = knowledge_hub.extract_text(image)

        self.assertIn("OCRIA: printed title", result)
        self.assertIn("MIRAGE: notebook on desk", result)

    def test_pdf_ingestion_combines_ocria_and_page_visual_context(self):
        with tempfile.TemporaryDirectory() as directory:
            pdf = Path(directory) / "report.pdf"
            pdf.write_bytes(b"pdf-bytes")
            with patch.object(knowledge_hub, "_ocria_extract", return_value="OCRIA: report text"), \
                 patch.object(knowledge_hub, "_mirage_pdf_visual_context", return_value="MIRAGE: chart with two bars"):
                result = knowledge_hub.extract_text(pdf)

        self.assertIn("OCRIA: report text", result)
        self.assertIn("MIRAGE: chart with two bars", result)


if __name__ == "__main__":
    unittest.main()
