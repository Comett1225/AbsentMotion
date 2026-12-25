import json
import sys
import tempfile
import unittest
from pathlib import Path

MCP_DIR = Path(__file__).resolve().parents[1]
if str(MCP_DIR) not in sys.path:
    sys.path.insert(0, str(MCP_DIR))

import launcher


class LauncherTest(unittest.TestCase):
    def test_parse_serve_and_install(self):
        args = launcher.make_parser().parse_args(["serve", "--root", "C:/repo", "--http", "--port", "9000"])
        self.assertEqual(args.command, "serve")
        self.assertTrue(args.http)
        self.assertEqual(args.port, 9000)
        inst = launcher.make_parser().parse_args(["install", "--root", "C:/repo", "--agent", "claude"])
        self.assertEqual(inst.agent, "claude")

    def test_find_root_explicit(self):
        with tempfile.TemporaryDirectory() as tmp:
            found = launcher.find_root(tmp)
            self.assertEqual(found, Path(tmp).resolve())

    def test_write_configs_all_agents(self):
        with tempfile.TemporaryDirectory() as tmp:
            written = launcher.write_configs(tmp, "C:/bin/absentmotion-mcp.exe", "all")
            self.assertEqual(len(written), 5)
            mcp_json = json.loads((Path(tmp) / ".mcp.json").read_text(encoding="utf-8"))
            self.assertEqual(mcp_json["mcpServers"]["absentmotion"]["command"], "C:/bin/absentmotion-mcp.exe")

    def test_verify_and_doctor(self):
        ver = launcher.verify_registry()
        self.assertTrue(ver["ok"])
        self.assertGreaterEqual(ver["tools"], 500)
        info = launcher.run_doctor()
        self.assertIn("disk_free_gb", info)


if __name__ == "__main__":
    unittest.main()
