#!/usr/bin/env python3
"""Antigravity PreToolUse hook -> .claude/hooks/guard.py.

Antigravity sends {"toolCall": {"name", "args"}, "cwd", "workspacePaths", ...} on stdin and expects
{"decision": "allow"|"deny", "reason": ...} on stdout. This adapter translates the call to the Claude Code hook
shape the guard understands, runs the guard, and translates its verdict back.

    --agent <name>   the subagent's role (set by .agents/hooks/<name>.json, referenced in its agent file).
                     Without it the call is the lead/main session: only the repo-wide rules apply
                     (no merge, no force push, no .env reads), as in .claude/settings.json.
Fails closed for subagents: if anything goes wrong, the call is denied.
"""
import json
import os
import re
import subprocess
import sys

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
GUARD = os.path.join(REPO, ".claude", "hooks", "guard.py")

PATH_KEYS = ("Path", "AbsolutePath", "TargetFile", "FilePath", "File", "path", "file_path")
DIR_KEYS = ("SearchPath", "SearchDirectory", "DirectoryPath", "Directory", "path")


def out(decision, reason=None):
    d = {"decision": decision}
    if reason:
        d["reason"] = reason
    sys.stdout.write(json.dumps(d))
    sys.exit(0)


def first(args, keys):
    for k in keys:
        v = args.get(k)
        if isinstance(v, str) and v:
            return v
    return None


def translate(name, args):
    """Antigravity tool call -> (claude tool_name, tool_input) or (None, None) if the guard has no rule for it."""
    n = name.lower()
    if n in ("run_command", "run_terminal_command", "send_command_input"):
        return "Bash", {"command": args.get("CommandLine") or args.get("Command") or args.get("Input") or ""}
    if n == "call_mcp_tool":
        server, tool = str(args.get("ServerName", "")), str(args.get("ToolName", ""))
        inp = args.get("Arguments") or {}
        if isinstance(inp, str):
            try:
                inp = json.loads(inp)
            except ValueError:
                inp = {}
        return f"mcp__{server}__{tool}", inp
    m = re.match(r"^mcp_([^_]+)_(.+)$", name)
    if m:
        return f"mcp__{m.group(1)}__{m.group(2)}", args
    if n in ("grep_search", "find_by_name", "list_dir", "search_files", "codebase_search", "list_directory"):
        return "Grep", {"path": first(args, DIR_KEYS)}
    path = first(args, PATH_KEYS)
    if not path:
        return None, None
    if n in ("read_file", "view_file", "view_file_outline", "view_code_item", "read_many_files"):
        return "Read", {"file_path": path}
    return "Write", {"file_path": path}  # write_file, edit_file, write_to_file, replace_file_content, ...


def lead_rules(tool, inp):
    """The repo-wide deny list of .claude/settings.json, for every caller."""
    if tool == "Bash":
        c = inp.get("command", "")
        if re.search(r"\bgh\s+pr\s+merge\b", c):
            out("deny", "Agents never merge PRs. The user reviews and merges.")
        if re.search(r"\bgit\s+push\b.*(\s-f\b|--force|\s\+)", c):
            out("deny", "Force push is not allowed.")
        if re.search(r"(^|[\s/\\'\"])\.env(\.[\w.-]+)?(\s|$|['\"])", c) and not re.search(r"\.env\.example", c):
            out("deny", "Reading .env files is not allowed (secrets).")
    path = inp.get("file_path") or ""
    if re.search(r"(^|[/\\])\.env(\.(?!example$)[\w.-]+)?$", path):
        out("deny", "Reading or writing .env files is not allowed (secrets).")


def main():
    agent = None
    if "--agent" in sys.argv:
        agent = sys.argv[sys.argv.index("--agent") + 1]
    try:
        data = json.loads(sys.stdin.read() or "{}")
        call = data.get("toolCall") or {}
        args = call.get("args") or {}
        tool, inp = translate(call.get("name", ""), args if isinstance(args, dict) else {})
        if tool is None:
            out("allow")
        lead_rules(tool, inp)
        if not agent:
            out("allow")
        cwd = args.get("Cwd") or data.get("cwd") or (data.get("workspacePaths") or [REPO])[0]
        payload = {"agent_type": agent, "tool_name": tool, "tool_input": inp, "cwd": cwd,
                   "scratchpad_dir": data.get("artifactDirectoryPath") or ""}
        r = subprocess.run([sys.executable, GUARD], input=json.dumps(payload), capture_output=True,
                           text=True, timeout=25)
        if r.returncode == 2:
            out("deny", (r.stderr or "blocked by guard").strip())
        if r.returncode != 0:
            out("deny", f"guard failed (exit {r.returncode}): {r.stderr.strip()[:500]}")
        out("allow")
    except SystemExit:
        raise
    except Exception as e:  # fail closed for subagents, open for the lead
        if agent:
            out("deny", f"guard adapter error ({type(e).__name__}: {e}); blocking to be safe. Tell the lead.")
        out("allow")


if __name__ == "__main__":
    main()
