#!/usr/bin/env python3
"""PreToolUse guard: enforces which files each subagent may read and write.

Runs before Read/Write/Edit/NotebookEdit/Grep/Glob/Bash calls. Calls from the main session (no
agent_type) are allowed. For a subagent, the rules come from ownership.json next to this file:
  - write: only under its own "write" prefixes (plus temp/scratch dirs outside the repo)
  - noRead: never read or search under these prefixes; nobody reads another agent's memory
  - Bash: heuristics block reading/writing forbidden paths, force pushes, merges, and commits
    that stage files the agent does not own or lack the "Agent: <name>" trailer.
Fails closed: any internal error blocks a subagent's call.
"""
import json
import os
import re
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))


def deny(reason):
    sys.stderr.write("BLOCKED by guardrail (.claude/hooks/guard.py): " + reason + "\n")
    sys.exit(2)


def load_policy():
    with open(os.path.join(HERE, "ownership.json"), encoding="utf-8") as f:
        return json.load(f)


def norm(p):
    return os.path.normcase(os.path.realpath(p)).replace("\\", "/")


def repo_root(start):
    d = start
    while d and not os.path.isdir(d):
        parent = os.path.dirname(d)
        if parent == d:
            return None
        d = parent
    try:
        out = subprocess.run(["git", "-C", d, "rev-parse", "--show-toplevel"],
                             capture_output=True, text=True, timeout=5)
    except Exception:
        return None
    return out.stdout.strip() or None if out.returncode == 0 else None


def rel_to_repo(path, cwd):
    """Returns (repo-relative path with '/' separators, inside_repo)."""
    absolute = path if os.path.isabs(path) else os.path.join(cwd, path)
    root = repo_root(os.path.dirname(absolute) if not os.path.isdir(absolute) else absolute)
    if not root:
        return norm(absolute), False
    a, r = norm(absolute), norm(root)
    if a == r:
        return "", True
    if a.startswith(r + "/"):
        return a[len(r) + 1:], True
    return a, False


def under(rel, prefixes):
    rel_l = rel.lower()
    for p in prefixes:
        p_l = p.lower()
        if rel_l == p_l.rstrip("/") or rel_l.startswith(p_l if p_l.endswith("/") else p_l + "/") or rel_l == p_l:
            return True
    return False


def other_memory_dirs(policy, agent):
    root = policy["agentMemoryRoot"]
    return [root + name + "/" for name in policy["agents"] if name != agent]


def is_temp(abs_path, data):
    candidates = [tempfile.gettempdir(), data.get("scratchpad_dir") or ""]
    a = norm(abs_path)
    return any(c and a.startswith(norm(c) + "/") for c in candidates)


def check_read(rel, inside, policy, agent, what):
    if not inside:
        return
    if under(rel, policy["agents"][agent]["noRead"]):
        deny(f"{agent} may not read {what} '{rel}'. Work only from the Notion story (AC + API contract).")
    if under(rel, other_memory_dirs(policy, agent)):
        deny(f"{agent} may not read another agent's memory ('{rel}'). Agents keep independent memory.")


def check_search_root(rel, inside, policy, agent):
    if not inside:
        return
    check_read(rel, inside, policy, agent, "path")
    # Searching a folder that CONTAINS a forbidden area would expose it.
    forbidden = policy["agents"][agent]["noRead"] + other_memory_dirs(policy, agent)
    for f in forbidden:
        if rel == "" or f.lower().startswith(rel.lower().rstrip("/") + "/"):
            allowed = ", ".join(policy["agents"][agent]["write"]) or "your own folders"
            deny(f"{agent} may not search '{rel or '<repo root>'}' because it contains '{f}'. "
                 f"Pass a narrower path, e.g. one of: {allowed}")


def check_write(rel, inside, abs_path, policy, agent, data):
    if not inside:
        if is_temp(abs_path, data):
            return
        deny(f"{agent} may only write inside the repository (or temp/scratch dirs), not '{abs_path}'.")
    allowed = policy["agents"][agent]["write"]
    if not under(rel, allowed):
        deny(f"{agent} may not modify '{rel}'. {agent} may only write under: {', '.join(allowed)}. "
             f"If a change is needed there, report it to the lead/orchestrator.")


WRITE_HINTS = re.compile(
    r"(>|\bsed\s+-i|\bperl\s+-i|\brm\b|\bmv\b|\bcp\b|\btee\b|\btouch\b|\bmkdir\b|\btruncate\b|"
    r"\bgit\s+(add|rm|mv|checkout|restore|reset|apply|stash|clean)\b|Set-Content|Out-File|Remove-Item|"
    r"Move-Item|Copy-Item|New-Item|\bpython\b|\bnode\b)")


def check_bash(cmd, cwd, policy, agent):
    c = cmd.replace("\\", "/")
    # Everyone: no merging, no force pushes, no pushes to main/develop, no hook bypass.
    if re.search(r"\bgh\s+pr\s+merge\b", c):
        deny("Agents never merge PRs. The user reviews and merges.")
    if re.search(r"\bgit\s+push\b.*(\s-f\b|--force|\s\+)", c):
        deny("Force push is not allowed.")
    if re.search(r"\bgit\s+push\b.*\b(main|develop)\b", c):
        deny("Agents push only feature/test branches, never main or develop.")
    if re.search(r"--no-verify\b", c):
        deny("--no-verify is not allowed.")
    if re.search(r"\bgh\s+repo\s+(delete|edit)\b|\bgh\s+secret\b|\bgh\s+api\b.*-X\s*(DELETE|PUT)", c):
        deny("Repository administration is reserved for the user.")

    me = policy["agents"][agent]
    no_read = me["noRead"] + other_memory_dirs(policy, agent)

    # Reading forbidden paths through the shell.
    for p in no_read:
        if re.search(r"(^|[\s\"'=:/])" + re.escape(p.rstrip("/")) + r"/", c):
            deny(f"{agent} may not access '{p}' (command mentions it).")
    if agent == "functional-tester":
        if re.search(r"\bsrc/main\b", c):
            deny("functional-tester may not read application source (src/main).")
        if re.search(r"\bgit\s+(show|diff|log\s+.*-p|log\s+.*--patch|blame|grep|cat-file|archive)\b", c) and \
                not re.search(r"--\s+(functional-tests|integration-tests)", c):
            deny("functional-tester: git show/diff/log -p/blame/grep must be limited with "
                 "'-- functional-tests' or '-- integration-tests'.")
        if re.search(r"\b(javap|jar\s+-?[xt]|unzip|jadx|cfr|procyon)\b", c):
            deny("functional-tester may not inspect application binaries. Test through the API only.")

    # Writing to paths the agent does not own (protected config, the other agent's area).
    if WRITE_HINTS.search(c):
        not_mine = [p for p in policy["protected"] + policy["testPaths"] + ["cricket-auction/", "docker/", "k8s/"]
                    if not under(p, me["write"])]
        for p in not_mine:
            if p.endswith("/") and under(p, [policy["agentMemoryRoot"] + agent + "/"]):
                continue
            pattern = r"(^|[\s\"'=:/])" + re.escape(p.rstrip("/")) + (r"/" if p.endswith("/") else r"\b")
            if re.search(pattern, c):
                if p == ".claude/" and policy["agentMemoryRoot"] + agent + "/" in c:
                    continue
                deny(f"{agent} may not modify '{p}' (command looks like it writes there).")

    # Commits: own files only, and an Agent trailer.
    if re.search(r"\bgit\s+commit\b", c):
        if re.search(r"\bgit\s+(add|rm|mv)\b", c):
            deny("Run 'git add' and 'git commit' as separate commands so staged files can be checked.")
        if re.search(r"\bgit\s+commit\b.*(\s-a\b|\s-am\b|--all\b)", c):
            deny("'git commit -a' is not allowed; stage your own files explicitly.")
        if f"Agent: {agent}" not in cmd:
            deny(f"Commits by {agent} must include the trailer: --trailer \"Agent: {agent}\"")
        staged = subprocess.run(["git", "-C", cwd, "diff", "--cached", "--name-only"],
                                capture_output=True, text=True, timeout=10)
        bad = [f for f in staged.stdout.split() if not under(f, me["write"])]
        if bad:
            deny(f"{agent} has staged files it does not own: {', '.join(bad[:10])}. Unstage them (git restore --staged).")


NOTION_FORBIDDEN_PROPS = {
    "developer": {"Tests Passed"},
    "functional-tester": {"Dev Done"},
    "ba-analyst": {"Dev Done", "Tests Passed"},
}


def check_notion(tool, inp, agent):
    """Story ownership in Notion: who may tick which box, and who may rewrite story content."""
    if not tool.endswith("notion-update-page") and not tool.endswith("notion-create-pages"):
        if re.search(r"notion-(delete|move)-pages|update-data-source|delete-databases", tool):
            deny(f"{agent} may not delete/move Notion pages or change database schemas. Ask the lead.")
        return
    props = inp.get("properties") or {}
    pages = inp.get("pages") or []
    all_props = [props] + [pg.get("properties") or {} for pg in pages if isinstance(pg, dict)]
    for pr in all_props:
        for name in NOTION_FORBIDDEN_PROPS.get(agent, set()):
            if name in pr:
                deny(f"{agent} may not set '{name}' in Notion.")
    if agent in ("developer", "functional-tester") and inp.get("command") in ("replace_content", "update_content"):
        deny(f"{agent} may not edit story or defect content. Append with insert_content (e.g. a Change Log line) "
             f"or use comments; requirement changes go to the BA.")


def main():
    data = json.load(sys.stdin)
    agent = data.get("agent_type")
    if not agent:
        return  # main session (lead/orchestrator): not restricted by this hook
    policy = load_policy()
    if agent not in policy["agents"]:
        return  # built-in helper agents (Explore, ...) are read-only or unrestricted by design
    tool = data.get("tool_name", "")
    inp = data.get("tool_input") or {}
    cwd = data.get("cwd") or os.getcwd()

    if tool.startswith("mcp__") and "otion" in tool:
        check_notion(tool, inp, agent)
        return
    if tool == "Bash":
        check_bash(inp.get("command", ""), cwd, policy, agent)
        return
    if tool in ("Grep", "Glob"):
        path = inp.get("path") or cwd
        rel, inside = rel_to_repo(path, cwd)
        check_search_root(rel, inside, policy, agent)
        return
    path = inp.get("file_path") or inp.get("notebook_path")
    if not path:
        return
    rel, inside = rel_to_repo(path, cwd)
    abs_path = path if os.path.isabs(path) else os.path.join(cwd, path)
    if tool == "Read":
        check_read(rel, inside, policy, agent, "file")
    else:
        check_read(rel, inside, policy, agent, "file")
        check_write(rel, inside, abs_path, policy, agent, data)


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:  # fail closed for subagents
        deny(f"guard error ({type(e).__name__}: {e}); blocking to be safe. Tell the lead.")
