#!/usr/bin/env python3
"""CI guardrail: every commit with an 'Agent: <name>' trailer may only touch that agent's paths.

Usage: python scripts/ci/check_ownership.py <base-ref> <head-ref>
Uses the same policy as the local hook (.claude/hooks/ownership.json). Commits without the trailer are
treated as made by a human or the lead and are not restricted.
"""
import json
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


def git(*args):
    return subprocess.run(["git", "-C", ROOT, *args], capture_output=True, text=True, check=True).stdout


def under(path, prefixes):
    return any(path == p.rstrip("/") or path.startswith(p.rstrip("/") + "/") for p in prefixes)


def can_write(path, rules):
    return under(path, rules["write"]) and not under(path, rules.get("noWrite", []))


def main(base, head):
    with open(os.path.join(ROOT, ".claude", "hooks", "ownership.json"), encoding="utf-8") as f:
        policy = json.load(f)["agents"]
    problems = []
    for sha in git("rev-list", "--no-merges", f"{base}..{head}").split():
        agent = git("log", "-1", "--format=%(trailers:key=Agent,valueonly,separator=%x2C)", sha).strip()
        if not agent:
            continue
        subject = git("log", "-1", "--format=%s", sha).strip()
        if agent not in policy:
            problems.append(f"{sha[:8]} '{subject}': unknown Agent trailer '{agent}'")
            continue
        files = git("diff-tree", "--no-commit-id", "--name-only", "-r", sha).split()
        bad = [f for f in files if not can_write(f, policy[agent])]
        if bad:
            problems.append(f"{sha[:8]} '{subject}' (Agent: {agent}) touches files it does not own: {', '.join(bad)}")
    if problems:
        print("Ownership check FAILED:\n  " + "\n  ".join(problems))
        return 1
    print("Ownership check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
