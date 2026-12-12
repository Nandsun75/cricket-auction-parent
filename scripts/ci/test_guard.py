#!/usr/bin/env python3
"""Self-test for .claude/hooks/guard.py. Run from the repo root: python scripts/ci/test_guard.py"""
import json, os, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
GUARD = os.path.join(ROOT, ".claude", "hooks", "guard.py")

def run(agent, tool, inp):
    data = {"tool_name": tool, "tool_input": inp, "cwd": ROOT}
    if agent:
        data["agent_type"] = agent
    p = subprocess.run([sys.executable, GUARD], input=json.dumps(data), capture_output=True, text=True)
    return p.returncode

A, B = "allow", "block"
J = lambda *p: os.path.join(ROOT, *p)
CASES = [
    # lead / main session: unrestricted
    (None, "Edit", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "FEAT002AuctionFT.java")}, A),
    # developer
    ("developer", "Edit", {"file_path": J("cricket-auction", "src", "main", "java", "X.java")}, A),
    ("developer", "Write", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "XTest.java")}, A),
    ("developer", "Write", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "FEAT002AuctionFT.java")}, B),
    ("developer", "Edit", {"file_path": J("cricket-auction", "src", "test", "resources", "functional", "data.json")}, B),
    ("developer", "Read", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "FEAT002AuctionFT.java")}, A),
    ("developer", "Edit", {"file_path": J("CLAUDE.md")}, B),
    ("developer", "Edit", {"file_path": J("pom.xml")}, B),
    ("developer", "Edit", {"file_path": J("cricket-auction", "pom.xml")}, A),
    ("developer", "Edit", {"file_path": J(".claude", "hooks", "guard.py")}, B),
    ("developer", "Write", {"file_path": J(".claude", "agent-memory", "developer", "MEMORY.md")}, A),
    ("developer", "Read", {"file_path": J(".claude", "agent-memory", "functional-tester", "MEMORY.md")}, B),
    ("developer", "Bash", {"command": "./mvnw -pl cricket-auction -am verify"}, A),
    ("developer", "Bash", {"command": "sed -i 's/a/b/' cricket-auction/src/test/java/com/cricketauction/functional/PlatformFT.java"}, B),
    ("developer", "Bash", {"command": "rm -rf cricket-auction/src/test/java/com/cricketauction/functional"}, B),
    ("developer", "Bash", {"command": "git add cricket-auction/src/main/java/com/cricketauction/auction/AuctionService.java"}, A),
    ("developer", "Bash", {"command": "echo x > .claude/hooks/ownership.json"}, B),
    ("developer", "Bash", {"command": "gh pr merge 3"}, B),
    ("developer", "Bash", {"command": "git push --force origin feature/FEAT-001-auth"}, B),
    ("developer", "Bash", {"command": "git push origin main"}, B),
    ("developer", "Bash", {"command": "git add -A && git commit -m x"}, B),
    ("developer", "Bash", {"command": "git commit -m 'feat: x'"}, B),
    ("developer", "Bash", {"command": "gh pr create --title 'FEAT-001: auth' --body x"}, A),
    # functional tester
    ("functional-tester", "Read", {"file_path": J("cricket-auction", "src", "main", "java", "X.java")}, B),
    ("functional-tester", "Read", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "ModularityTest.java")}, B),
    ("functional-tester", "Read", {"file_path": J("cricket-auction", "pom.xml")}, B),
    ("functional-tester", "Read", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "FEAT002AuctionFT.java")}, A),
    ("functional-tester", "Write", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "FEAT002AuctionFT.java")}, A),
    ("functional-tester", "Write", {"file_path": J("cricket-auction", "src", "test", "resources", "functional", "players.xlsx")}, A),
    ("functional-tester", "Edit", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "XTest.java")}, B),
    ("functional-tester", "Read", {"file_path": J("cricket-auction", "target", "failsafe-reports", "x.txt")}, A),
    ("functional-tester", "Grep", {"pattern": "class", "path": ROOT}, B),
    ("functional-tester", "Grep", {"pattern": "class"}, B),
    ("functional-tester", "Grep", {"pattern": "x", "path": J("cricket-auction", "src", "test")}, B),
    ("functional-tester", "Glob", {"pattern": "**/*.java", "path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional")}, A),
    ("functional-tester", "Read", {"file_path": J("docs", "architecture.md")}, A),
    ("functional-tester", "Bash", {"command": "cat cricket-auction/src/main/java/X.java"}, B),
    ("functional-tester", "Bash", {"command": "cat cricket-auction/src/test/java/com/cricketauction/ModularityTest.java"}, B),
    ("functional-tester", "Bash", {"command": "grep -r Bid src/main"}, B),
    ("functional-tester", "Bash", {"command": "grep -r Bid ."}, B),
    ("functional-tester", "Bash", {"command": "git diff develop"}, B),
    ("functional-tester", "Bash", {"command": "git diff develop -- cricket-auction/src/test/java/com/cricketauction/functional"}, A),
    ("functional-tester", "Bash", {"command": "git diff develop -- cricket-auction"}, B),
    ("functional-tester", "Bash", {"command": "./mvnw -B -pl cricket-auction verify -DskipUnitTests"}, A),
    ("functional-tester", "Bash", {"command": "git add cricket-auction/src/test/java/com/cricketauction/functional/FEAT002AuctionFT.java"}, A),
    ("functional-tester", "Bash", {"command": "rm cricket-auction/src/main/resources/application.yml"}, B),
    ("functional-tester", "Bash", {"command": "unzip -l cricket-auction/target/cricket-auction.jar"}, B),
    # Notion
    ("developer", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Dev Done": "__YES__"}}, A),
    ("developer", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Tests Passed": "__YES__"}}, B),
    ("functional-tester", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Dev Done": "__YES__"}}, B),
    ("functional-tester", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Tests Passed": "__YES__"}}, A),
    ("developer", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "replace_content", "new_str": "x"}, B),
    ("developer", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "insert_content", "content": "| 2026-12-11 | developer | In Progress |"}, A),
    ("ba-analyst", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "replace_content", "new_str": "x"}, A),
    ("functional-tester", "mcp__claude_ai_Notion__notion-delete-pages", {"page_ids": ["x"]}, B),
    # Change Log: appending one dated table row is allowed; anything else in update_content is not
    ("functional-tester", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</table>", "new_str": "<tr><td>2026-12-12</td><td>functional-tester</td><td>tests ready</td></tr>\n</table>"}]}, A),
    ("functional-tester", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</table>", "new_str": "AC-9 changed\n</table>"}]}, B),
    ("developer", "mcp__notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "<td>In Testing</td></tr>", "new_str": "<td>In Testing</td></tr>\n<tr><td>2026-12-12</td><td>developer</td><td>Fixed DEF-5</td></tr>"}]}, A),
    ("functional-tester", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</tr>", "new_str": "</tr><tr><td>2026-12-12</td><td>tester</td><td>Verified</td></tr>"}]}, A),
    ("developer", "mcp__notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "AC-3 Given", "new_str": "AC-3 When"}]}, B),
    ("developer", "mcp__notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</tr>", "new_str": "</tr><tr><td>no date</td></tr>"}]}, B),
    ("functional-tester", "mcp__notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</tr>", "new_str": "</tr><tr><td>2026-12-12</td></tr>\nAC-21 Given a new rule"}]}, B),
    ("developer", "mcp__notion__notion-update-page", {"page_id": "x", "command": "update_content", "content_updates": [{"old_str": "</tr>", "new_str": "</tr><tr><td>2026-12-12</td></tr>", "replace_all_matches": True}]}, B),
    # BA
    ("ba-analyst", "Write", {"file_path": J("docs", "x.md")}, B),
    ("ba-analyst", "Write", {"file_path": J(".claude", "agent-memory", "ba-analyst", "MEMORY.md")}, A),
    ("ba-analyst", "Read", {"file_path": J("docs", "architecture.md")}, A),
    ("developer", "Bash", {"command": "gh run list --branch develop --workflow ci.yml --limit 1 --json conclusion,headSha,url"}, A),
    ("developer", "Bash", {"command": "gh workflow run ci.yml --ref feature/FEAT-002-auction-crud"}, A),
    ("developer", "Bash", {"command": "git switch -c feature/FEAT-002-auction-crud origin/develop"}, A),
    ("developer", "Bash", {"command": "git merge origin/develop"}, A),
    ("developer", "Bash", {"command": "git push -u origin feature/FEAT-002-auction-crud"}, A),
    ("developer", "Bash", {"command": "gh pr checks 7 --watch"}, A),
    ("functional-tester", "Bash", {"command": "gh pr checks 7"}, A),
    # URLs and worktrees
    ("architect", "Bash", {"command": "curl -X POST https://api.notion.com/v1/file_uploads/abc/send -H 'Notion-Version: 2022-06-28' -F file=@docs/design/EPIC-001/hld.png"}, A),
    ("developer", "Bash", {"command": "curl -s https://api.github.com/repos/x/y"}, A),
    ("architect", "Bash", {"command": "git worktree add .worktrees/EPIC-001-design -b design/EPIC-001-x origin/develop"}, A),
    ("functional-tester", "Bash", {"command": "git worktree add .worktrees/FEAT-002-tests -b test/FEAT-002-x develop"}, A),
    ("functional-tester", "Bash", {"command": "cat .worktrees/FEAT-002-tests/cricket-auction/pom.xml"}, B),
    ("functional-tester", "Bash", {"command": "cat .worktrees/FEAT-002-tests/cricket-auction/src/test/java/com/cricketauction/functional/PlatformFT.java"}, A),
    ("architect", "Bash", {"command": "echo x > .worktrees/EPIC-001-design/cricket-auction/pom.xml"}, B),
    # architect
    ("architect", "Write", {"file_path": J("docs", "design", "EPIC-001", "hld.html")}, A),
    ("architect", "Write", {"file_path": J("docs", "decisions", "0015-x.md")}, A),
    ("architect", "Write", {"file_path": J(".claude", "agent-memory", "architect", "MEMORY.md")}, A),
    ("architect", "Read", {"file_path": J("cricket-auction", "src", "main", "java", "com", "cricketauction", "auction", "package-info.java")}, A),
    ("architect", "Edit", {"file_path": J("cricket-auction", "src", "main", "java", "X.java")}, B),
    ("architect", "Write", {"file_path": J("cricket-auction", "src", "test", "java", "com", "cricketauction", "functional", "X.java")}, B),
    ("architect", "Edit", {"file_path": J("CLAUDE.md")}, B),
    ("architect", "Edit", {"file_path": J(".claude", "agents", "architect.md")}, B),
    ("architect", "Read", {"file_path": J(".claude", "agent-memory", "ba-analyst", "MEMORY.md")}, B),
    ("architect", "Bash", {"command": "git add docs/design/EPIC-001/hld.html docs/design/EPIC-001/hld.png"}, A),
    ("architect", "Bash", {"command": "echo x > cricket-auction/pom.xml"}, B),
    ("architect", "Bash", {"command": "git push origin develop"}, B),
    ("architect", "Bash", {"command": "gh pr merge 5"}, B),
    ("architect", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Status": "Awaiting Approval"}}, A),
    ("architect", "mcp__claude_ai_Notion__notion-update-page", {"page_id": "x", "command": "update_properties", "properties": {"Dev Done": "__YES__"}}, B),
    ("architect", "mcp__claude_ai_Notion__notion-update-data-source", {"data_source_id": "x"}, B),
]

fails = 0
for agent, tool, inp, want in CASES:
    got = B if run(agent, tool, inp) == 2 else A
    ok = got == want
    fails += not ok
    print(("PASS" if ok else "FAIL"), f"{agent or 'lead'} {tool} {json.dumps(inp)[:90]} -> {got}")
print(f"\n{len(CASES) - fails}/{len(CASES)} passed")
sys.exit(1 if fails else 0)
