# ADR-0007: One final_log JSON event per request, via Spring Boot structured logging

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
Every API request must produce exactly one log event with its whole story, searchable in Loki.

## Decision
`FinalLogFilter` (first filter, `/api/*`) plus a thread-safe `RequestLogContext` collect events; output uses Boot's built-in structured logging (logstash JSON) with SLF4J key-values, no extra encoder library. MDC and context propagate to executors through `ContextPropagatingTaskDecorator`. Alloy ships container logs to Loki and labels `logType`.

## Consequences
Request bodies are logged only when the app read them (a request rejected before reading has `body: null`). Work that finishes after the response is logged with the same `requestId` but is not part of the final_log.
