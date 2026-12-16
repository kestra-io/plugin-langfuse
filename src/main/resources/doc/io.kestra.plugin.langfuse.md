# How to use the Langfuse plugin

This plugin lets flows manage prompts, read traces and write evaluation scores in [Langfuse](https://langfuse.com),
on Langfuse Cloud or a self-hosted instance. See the [Langfuse public API reference](https://api.reference.langfuse.com)
for the underlying API.

## Authentication

Every task and trigger authenticates with the project API key pair, sent as HTTP Basic credentials:

- `publicKey` (required, [secret](https://kestra.io/docs/concepts/secret)) - the `pk-lf-...` key, used as username.
- `secretKey` (required, [secret](https://kestra.io/docs/concepts/secret)) - the `sk-lf-...` key, used as password.
- `host` (optional) - defaults to `https://cloud.langfuse.com` (EU). Use `https://us.cloud.langfuse.com` for the US
  cloud, or your own URL when self-hosting. Do not add `/api/public`, it is appended for you.

Create keys in the Langfuse project settings. Store them as Kestra secrets, or set them once for a namespace with
[plugin defaults](https://kestra.io/docs/workflow-components/plugin-defaults). A `401` means the key pair does not
match or `host` points to the wrong region.

## Gotchas

- **`version` is renamed `promptVersion` on inputs.** `version` is reserved by Kestra for tasks. Outputs still use `version`.
- **Rate limits.** A `429` fails the task with the `Retry-After` value in the message. Add a `retry` on the task to wait and try again.
- **`latest` cannot be set.** Langfuse manages the `latest` label itself.
- **No official SDK.** The plugin calls the REST API through Kestra's HTTP client, because the Java SDK has no trace list/get nor v2 scores list endpoints.

## Tasks

### Prompts (`io.kestra.plugin.langfuse.prompts`)

- `Get` - fetches a prompt by `name` with `label` or `promptVersion` (not both). With neither, Langfuse serves the
  `production` label. Outputs `name`, `version`, `labels`, `type`, `prompt` (a string for text prompts, a list of
  messages for chat prompts) and `config`.
- `Create` - creates a new version. `promptType` `TEXT` uses `text`, `CHAT` uses `messages`. Optional `labels`, `tags`,
  `config`, `commitMessage`. Langfuse moves a label from the previous version to the new one.
- `UpdateLabels` - replaces the labels of `promptVersion` with `labels`.

### Traces (`io.kestra.plugin.langfuse.traces`)

- `List` - lists traces, filtered by `name`, `userId`, `sessionId`, `tags`, `fromTimestamp`, `toTimestamp`.
- `Get` - fetches one trace by `traceId` with observations, scores, cost and latency, in the `trace` output.

### Scores (`io.kestra.plugin.langfuse.scores`)

- `Create` - scores a `traceId` (optionally one `observationId`). `dataType` is `NUMERIC` (default), `BOOLEAN` or
  `CATEGORICAL`; `value` must match it.
- `List` - lists scores, filtered by `name`, `traceId`, `observationId`, `userId`, `dataType` and timestamps.

Both list tasks (and `traces.Trigger`) share `fetchType` (`FETCH`, `FETCH_ONE`, `STORE`), `maxResults` (default `1000`)
and `pageSize` (default `50`), and output `size` plus `rows`, `row` or `uri`. Prefer `STORE` for large result sets.

## Triggers

- `prompts.Trigger` - polls the version behind `name` and `label` (default `production`) and fires when it changes.
  The first poll only records the version. Outputs `name`, `label`, `version`, `previousVersion`.
- `traces.Trigger` - polls traces oldest first and fires one execution per poll with every trace not delivered yet.
  The first poll starts at `fromTimestamp`, or one `interval` before now. Outputs `size` plus `rows` or `uri`.

Both triggers poll every `PT1M` by default and keep their state in the namespace KV store, per flow and trigger id.
If the KV write fails after an execution is emitted, the next poll can emit one duplicate. Traces ingested late with
a timestamp older than the last delivered trace are not delivered.
