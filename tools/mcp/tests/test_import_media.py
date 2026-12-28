import unittest
from pathlib import Path

from amcp import REGISTRY
from amcp.core import ToolError

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "build" / "mcp" / "test" / "work"


class ImportMediaTest(unittest.TestCase):
    def setUp(self):
        WORK.mkdir(parents=True, exist_ok=True)
        (WORK / "media").mkdir(exist_ok=True)
        (WORK / "media" / "asset").mkdir(exist_ok=True)
        (WORK / "media" / "asset" / "shot.mp4").write_bytes(b"x" * 2048)
        (WORK / "media" / "shot.mp4").write_bytes(b"y" * 2048)
        (WORK / "scene_probe.xml").write_text(
            '<scene width="100" height="100"><media uri="/storage/emulated/0/media/asset/shot.mp4" size="2048"/>'
            '<media uri="/storage/emulated/0/media/nowhere.png" size="2048"/></scene>', encoding="utf-8")

    def raw(self, tool, args):
        return REGISTRY.call(tool, args, ROOT)

    def test_import_check_media_rules(self):
        result = self.raw("import.check_media", {"xml": "build/mcp/test/work/scene_probe.xml",
                                                 "folders": ["build/mcp/test/work/media"]})["result"]
        rows = {r["name"]: r for r in result["report"]}
        self.assertEqual(rows["shot.mp4"]["status"], "found")
        self.assertIn(rows["shot.mp4"]["rule"], ("name+size+path", "name+size"))
        self.assertEqual(rows["nowhere.png"]["status"], "missing")

    def test_import_relink_simulate_writes_report(self):
        out = "build/mcp/test/work/import_report.md"
        result = self.raw("import.relink_simulate", {"scenes": ["build/mcp/test/work/scene_probe.xml"],
                                                     "folders": ["build/mcp/test/work/media"], "out": out})["result"]
        self.assertTrue((ROOT / out).exists())
        self.assertEqual(result["total"]["missing"], 1)

    def test_import_check_media_rejects_bad_xml_path(self):
        with self.assertRaises(ToolError):
            self.raw("import.check_media", {"xml": "nope/missing.xml"})


if __name__ == "__main__":
    unittest.main()
