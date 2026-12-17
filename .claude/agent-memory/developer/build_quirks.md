---
name: build-quirks
description: Shell/guard quirks when running Maven and git as developer agent
metadata:
  type: feedback
---

The guard hook denies any Bash command that contains a `>` (including `2>&1`, `>` in grep patterns) together with a token such as `mvnw`, `application.yml`, `docs/decisions`. It reports "may not modify ...".

**How to apply:** run `./mvnw -B verify | tail -30` with no redirects; read files with the Read tool instead of `cat` on config paths. Full `verify` needs Docker Desktop running (Testcontainers); check `docker info` first, otherwise ApplicationContextTest and the functional tests fail with "Could not find a valid Docker environment".
