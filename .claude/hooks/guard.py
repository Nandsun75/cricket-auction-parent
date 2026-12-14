#!/usr/bin/env python3
"""PreToolUse guard: enforces what each subagent may read, write and change in Notion.

Rules live in ownership.json next to this file. Calls from the main session (no agent_type) are allowed.
For a subagent:
  - write: only under its "write" prefixes and not under "noWrite" (plus temp/scratch dirs outside the repo)
  - read/search: nothing under "noRead" unless under "readAllow"; never another agent's memory
  - Bash: path tokens are checked with the same rules; plus no merges, force pushes, pushes to
    main/develop, hook bypass; commits must carry "Agent: <name>" and stage only owned files
  - Notion: who may tick Dev Done / Tests Passed; developer and tester may not rewrite page content
Fails closed: an internal error blocks the subagent's call.
"""
import json
import os
import re
import shlex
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
    return (out.stdout.strip() or None) if out.returncode == 0 else None


def rel_to_repo(path, cwd):
    """Returns (repo-relative path with '/' separators, inside_repo)."""
    absolute = path if os.path.isabs(path) else os.path.join(cwd, path)
    root = repo_root(absolute if os.path.isdir(absolute) else os.path.dirname(absolute))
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
        base = p_l.rstrip("/")
        if rel_l == base or rel_l.startswith(base + "/"):
            return True
    return False


def can_write(rel, me):
    return under(rel, me["write"]) and not under(rel, me["noWrite"])


def other_memory_dirs(policy, agent):
    return [policy["agentMemoryRoot"] + name + "/" for name in policy["agents"] if name != agent]


def can_read(rel, policy, agent):
    me = policy["agents"][agent]
    if under(rel, other_memory_dirs(policy, agent)):
        return False
    return not under(rel, me["noRead"]) or under(rel, me["readAllow"])


def is_temp(abs_path, data):
    a = norm(abs_path)
    return any(c and a.startswith(norm(c) + "/") for c in (tempfile.gettempdir(), data.get("scratchpad_dir") or ""))


def check_read(rel, inside, policy, agent):
    if inside and not can_read(rel, policy, agent):
        allowed = policy["agents"][agent]["readAllow"]
        deny(f"{agent} may not read '{rel}'."
             + (f" Inside it you may read only: {', '.join(allowed)}." if allowed else "")
             + " Work from the Notion story (acceptance criteria + API contract).")


def check_search_root(rel, inside, policy, agent):
    """A search root must not contain any unreadable area."""
    if not inside:
        return
    check_read(rel, inside, policy, agent)
    me = policy["agents"][agent]
    for f in me["noRead"] + other_memory_dirs(policy, agent):
        if rel == "" or f.lower().startswith(rel.lower().rstrip("/") + "/"):
            deny(f"{agent} may not search '{rel or '<repo root>'}' because it contains '{f}'. "
                 f"Search a narrower path you may read, e.g. {', '.join(me['readAllow'] or me['write'])}")


def check_write(rel, inside, abs_path, policy, agent, data):
    me = policy["agents"][agent]
    if not inside:
        if is_temp(abs_path, data):
            return
        deny(f"{agent} may only write inside the repository (or temp/scratch dirs), not '{abs_path}'.")
    if not can_write(rel, me):
        deny(f"{agent} may not modify '{rel}'. Writable: {', '.join(me['write'])}"
             + (f" except {', '.join(me['noWrite'])}" if me["noWrite"] else "")
             + ". If a change is needed there, report it to the lead.")


WRITE_HINTS = re.compile(
    r"(>|\bsed\s+-i|\bperl\s+-i|\brm\b|\bmv\b|\bcp\b|\btee\b|\btouch\b|\bmkdir\b|\btruncate\b|\bln\b|"
    r"\bgit\s+(add|rm|mv|checkout|restore|reset|apply|stash|clean)\b|Set-Content|Out-File|Remove-Item|"
    r"Move-Item|Copy-Item|New-Item|\bpython\b|\bnode\b|\bawk\b)")

KNOWN_ROOTS = ("cricket-auction/", "docker/", "k8s/", "docs/", ".claude/", ".github/", "scripts/", ".mvn/",
               "src/", "CLAUDE.md", "AGENTS.md", "pom.xml", "mvnw", ".worktrees/", ".agents/")


def path_tokens(cmd, cwd):
    """Repo-relative paths mentioned in a shell command (tokens that contain a '/' or name a root file)."""
    try:
        tokens = shlex.split(cmd.replace("\\", "/"), posix=True)
    except ValueError:
        tokens = cmd.replace("\\", "/").split()
    found = []
    for t in tokens:
        if "://" in t:  # URLs (https://api.notion.com/...) are not paths; splitting on ':' made them UNC paths
            continue
        for piece in re.split(r"[=:,;|&<>()]", t):
            piece = piece.strip("'\"")
            if piece.startswith("./"):
                piece = piece[2:]
            if not piece or piece.startswith("-") or "://" in piece:
                continue
            if "/" in piece or piece in ("CLAUDE.md", "AGENTS.md", "pom.xml", "mvnw", "mvnw.cmd"):
                if os.path.isabs(piece) or re.match(r"^[A-Za-z]:/", piece):
                    rel, inside = rel_to_repo(piece, cwd)
                    if inside:
                        found.append(rel)
                else:
                    # A path inside a git worktree is governed like the same path in the main checkout.
                    found.append(re.sub(r"^\.worktrees/[^/]+/", "", piece))
    return found


def check_bash(cmd, cwd, policy, agent):
    c = cmd.replace("\\", "/")
    me = policy["agents"][agent]
    # Everyone: no merging, no force pushes, no pushes to main/develop, no hook bypass, no repo admin.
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

    paths = path_tokens(cmd, cwd)
    writes = bool(WRITE_HINTS.search(c))
    for p in paths:
        # Reads: a path token naming something inside an unreadable area (bare module names like
        # `-pl cricket-auction` are fine: only tokens that go INTO the folder count).
        if "/" in p and not can_read(p, policy, agent):
            deny(f"{agent} may not access '{p}'.")
        if writes and p.startswith(KNOWN_ROOTS) and not can_write(p, me):
            if "/" in p or p in ("CLAUDE.md", "AGENTS.md", "pom.xml", "mvnw", "mvnw.cmd"):
                deny(f"{agent} may not modify '{p}' (the command looks like it writes there).")

    if agent == "functional-tester":
        if re.search(r"\bsrc/main\b", c):
            deny("functional-tester may not read application source (src/main).")
        if re.search(r"\bgit\s+(show|diff|log\s+.*-p|log\s+.*--patch|blame|grep|cat-file|archive)\b", c):
            limited = re.search(r"\s--\s+(\S+)", c)
            if not limited or not all(can_read(x, policy, agent) for x in c.split(" -- ", 1)[1].split()):
                deny("functional-tester: git show/diff/log -p/blame/grep must be limited to your own paths, "
                     "e.g. '-- cricket-auction/src/test/java/com/cricketauction/functional'.")
        if re.search(r"\b(javap|jar\s+-?[xt]|unzip|jadx|cfr|procyon)\b", c):
            deny("functional-tester may not inspect application binaries. Test through the API only.")
        if re.search(r"\b(grep|rg|find|ls|tree|cat|less|head|tail)\b", c) and re.search(r"(^|\s)(\.|cricket-auction|src)(\s|$)", c):
            deny("functional-tester: point grep/find/ls at your own folder, not '.', 'cricket-auction' or 'src'.")

    if re.search(r"\bgit\s+commit\b", c):
        if re.search(r"\bgit\s+(add|rm|mv)\b", c):
            deny("Run 'git add' and 'git commit' as separate commands so staged files can be checked.")
        if re.search(r"\bgit\s+commit\b.*(\s-a\b|\s-am\b|--all\b)", c):
            deny("'git commit -a' is not allowed; stage your own files explicitly.")
        if f"Agent: {agent}" not in cmd:
            deny(f"Commits by {agent} must include the trailer: --trailer \"Agent: {agent}\"")
        staged = subprocess.run(["git", "-C", cwd, "diff", "--cached", "--name-only"],
                                capture_output=True, text=True, timeout=10)
        bad = [f for f in staged.stdout.split() if not can_write(f, me)]
        if bad:
            deny(f"{agent} has staged files it does not own: {', '.join(bad[:10])}. Unstage them (git restore --staged).")


NOTION_FORBIDDEN_PROPS = {
    "developer": {"Tests Passed"},
    "functional-tester": {"Dev Done"},
    "ba-analyst": {"Dev Done", "Tests Passed"},
    "architect": {"Dev Done", "Tests Passed"},
}


def is_row_append(updates):
    """True when every update only adds dated table rows (e.g. a Change Log line) right after or right before
    the matched text (e.g. before `</table>`), leaving the matched text itself unchanged."""
    if not isinstance(updates, list) or not updates:
        return False
    for u in updates:
        if not isinstance(u, dict) or u.get("replace_all_matches"):
            return False
        old, new = u.get("old_str") or "", u.get("new_str") or ""
        if not old or len(new) <= len(old):
            return False
        if new.startswith(old):
            added = new[len(old):].strip()
        elif new.endswith(old):
            added = new[:-len(old)].strip()
        else:
            return False
        rows = re.findall(r"<tr\b.*?</tr>", added, re.S)
        if not rows or re.sub(r"<tr\b.*?</tr>", "", added, flags=re.S).strip():
            return False
        if not all(re.search(r"\b20\d\d-\d\d-\d\d\b", r) for r in rows):
            return False
    return True


def check_notion(tool, inp, agent):
    if re.search(r"notion-(delete|move)-pages|update-data-source|delete-databases", tool):
        deny(f"{agent} may not delete/move Notion pages or change database schemas. Ask the lead.")
    if not (tool.endswith("notion-update-page") or tool.endswith("notion-create-pages")):
        return
    all_props = [inp.get("properties") or {}] + [
        pg.get("properties") or {} for pg in (inp.get("pages") or []) if isinstance(pg, dict)]
    for pr in all_props:
        for name in NOTION_FORBIDDEN_PROPS.get(agent, set()):
            if name in pr:
                deny(f"{agent} may not set '{name}' in Notion.")
    if agent in ("developer", "functional-tester") and inp.get("command") == "update_content" \
            and is_row_append(inp.get("content_updates")):
        return
    if agent in ("developer", "functional-tester") and inp.get("command") in ("replace_content", "update_content"):
        deny(f"{agent} may not edit story or defect content. Append with insert_content (e.g. a Change Log line) "
             f"or use comments; requirement changes go to the BA.")


def main():
    data = json.load(sys.stdin)
    agent = data.get("agent_type")
    if not agent:
        return  # main session (lead/orchestrator)
    policy = load_policy()
    if agent not in policy["agents"]:
        return  # built-in helper agents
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
        rel, inside = rel_to_repo(inp.get("path") or cwd, cwd)
        check_search_root(rel, inside, policy, agent)
        return
    path = inp.get("file_path") or inp.get("notebook_path")
    if not path:
        return
    rel, inside = rel_to_repo(path, cwd)
    check_read(rel, inside, policy, agent)
    if tool != "Read":
        check_write(rel, inside, path if os.path.isabs(path) else os.path.join(cwd, path), policy, agent, data)


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:  # fail closed for subagents
        deny(f"guard error ({type(e).__name__}: {e}); blocking to be safe. Tell the lead.")
