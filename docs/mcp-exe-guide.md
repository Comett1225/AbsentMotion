# AbsentMotion MCP Desktop Launcher Guide

`absentmotion-mcp.exe` is a standalone single-file launcher for the AbsentMotion MCP server. It requires **no Python installation**.

---

## 1. For Humans

### Quick Start
1. Download `absentmotion-mcp.exe` from GitHub Releases and place it in a folder (e.g. `C:\Tools\absentmotion-mcp\`).
2. You do not need to double-click it. Open PowerShell in that folder.
3. Run:
   ```powershell
   .\absentmotion-mcp.exe install --root C:\path\to\AbsentMotion
   ```
4. Verify your environment:
   ```powershell
   .\absentmotion-mcp.exe doctor
   .\absentmotion-mcp.exe verify
   ```

### Manual Config Snippets

Replace `C:\Tools\absentmotion-mcp.exe` and `C:\path\to\AbsentMotion` with your actual paths.

**Claude Desktop / `.mcp.json`:**
```json
{
  "mcpServers": {
    "absentmotion": {
      "command": "C:\\Tools\\absentmotion-mcp.exe",
      "args": ["serve", "--root", "C:\\path\\to\\AbsentMotion"]
    }
  }
}
```

**Cursor (`.cursor/mcp.json`):**
```json
{
  "mcpServers": {
    "absentmotion": {
      "command": "C:\\Tools\\absentmotion-mcp.exe",
      "args": ["serve", "--root", "C:\\path\\to\\AbsentMotion"]
    }
  }
}
```

**OpenCode (`opencode.json`):**
```json
{
  "mcp": {
    "absentmotion": {
      "type": "local",
      "command": ["C:\\Tools\\absentmotion-mcp.exe", "serve", "--root", "C:\\path\\to\\AbsentMotion"],
      "enabled": true
    }
  }
}
```

**Gemini CLI (`.gemini/settings.json`):**
```json
{
  "mcpServers": {
    "absentmotion": {
      "command": "C:\\Tools\\absentmotion-mcp.exe",
      "args": ["serve", "--root", "C:\\path\\to\\AbsentMotion"]
    }
  }
}
```

**Codex (`.codex/config.toml`):**
```toml
[mcp_servers.absentmotion]
command = "C:/Tools/absentmotion-mcp.exe"
args = ["serve", "--root", "C:/path/to/AbsentMotion"]
```

### FAQ
- **Antivirus warning on onefile exe:** PyInstaller `--onefile` binaries unpack to `%TEMP%` and occasionally trigger false positives. Add an exclusion for `absentmotion-mcp.exe` or build from source via `python tools/mcp/build_exe.py`.
- **Updating:** Replace `absentmotion-mcp.exe` with the new binary and re-run `install --root <repo>`.
- **Logs & caches:** Stored under `<repo>/build/mcp/` (`audit.jsonl`, `models/`, `work/`, `cache/`).
- **Optional AI packages (`onnxruntime`, `faster-whisper`):** Excluded from the exe to keep it lightweight.

---

## 2. For AI Agents

You are an AI coding agent connecting to AbsentMotion MCP over **stdio**:
- `command`: `<path-to>/absentmotion-mcp.exe`
- `args`: `["serve", "--root", "<repo-path>"]`

First calls:
1. `capabilities.search` (find relevant tools by task keyword)
2. `capabilities.manifest` (inspect full schema if needed)
3. `runtime.ping` (verify server health)

Rules:
- Write generated artifacts, caches, and logs **only** under `build/mcp/`.
- Do not commit secrets, tokens, or downloaded models.
