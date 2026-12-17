# Kestra Langfuse Plugin

## What

- Provides plugin components under `io.kestra.plugin.langfuse` for [Langfuse](https://langfuse.com) (cloud or self-hosted).
- Sub-packages: `prompts` (`Get`, `Create`, `UpdateLabels`, `Trigger`), `traces` (`List`, `Get`, `Trigger`), `scores` (`Create`, `List`).

## Why

- Flows that call LLMs can fetch and publish prompts, read traces and write evaluation scores in Langfuse without custom scripts.
- The polling triggers start flows when a prompt version changes or new traces arrive.

## How

### Architecture

Single-module plugin, source packages under `io.kestra.plugin.langfuse`. It calls the Langfuse REST API (`<host>/api/public`) with HTTP Basic auth (public key as user, secret key as password) through Kestra's HTTP client. The official `langfuse-java` SDK is not used: version 0.3.0 has no trace list/get nor scores list endpoints and bypasses Kestra's HTTP client. Langfuse Cloud removed `/traces` and `/v2/scores` (HTTP 410): traces are rebuilt from `/v2/observations` (`TraceAggregator`), scores are listed with `/v3/scores` and created with the batch `POST /scores`. Both list endpoints use cursor pagination.

No infrastructure is needed. Tests use WireMock.

### Key Plugin Classes

- `io.kestra.plugin.langfuse.LangfuseConnectionInterface`: `host` (default `https://cloud.langfuse.com`), `publicKey`, `secretKey`.
- `io.kestra.plugin.langfuse.LangfuseClient`: HTTP wrapper, host normalization, error mapping, pagination walk.
- `io.kestra.plugin.langfuse.AbstractLangfuseTask`, `AbstractLangfuseTrigger`: connection properties for tasks and triggers; the trigger base also keeps state in the namespace KV store.
- `io.kestra.plugin.langfuse.AbstractLangfuseListTask`: shared `fetchType`, `maxResults`, `pageSize` and timestamps for list tasks; `FetchCollector` and `FetchOutput` build `rows`/`row`/`uri`/`size`.
- `io.kestra.plugin.langfuse.prompts.Get`, `Create`, `UpdateLabels`, `Trigger`; output `PromptOutput`.
- `io.kestra.plugin.langfuse.traces.List`, `Get`, `Trigger`; `TraceAggregator` groups observations by trace id.
- `io.kestra.plugin.langfuse.scores.Create`, `List`.

### Project Structure

```
plugin-langfuse/
├── src/main/java/io/kestra/plugin/langfuse/
│   ├── prompts/
│   ├── traces/
│   └── scores/
├── src/main/resources/{metadata,doc,icons}/
├── src/test/java/io/kestra/plugin/langfuse/
├── src/test/resources/sanity-checks/
├── build.gradle
└── README.md
```

### Important Commands

- `./gradlew test` runs the WireMock-based tests.
- `./gradlew build` builds and lints the plugin docs.

## Local rules

- `version` is reserved by Kestra tasks: prompt version inputs are named `promptVersion`.
- Task `type` and `id` are reserved too: use `promptType` and `scoreId`.
- Triggers keep their watermark in the namespace KV store with length-prefixed keys.

## References

- https://kestra.io/docs/plugin-developer-guide
- https://kestra.io/docs/plugin-developer-guide/contribution-guidelines
- https://api.reference.langfuse.com

## Agents

This is a Kestra plugin repository (prefixed `plugin-`). Coding tasks must be delegated to the `kestra-plugins:developer` agent.
