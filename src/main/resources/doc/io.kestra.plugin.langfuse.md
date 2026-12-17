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

## Network access

`host` is not restricted to public addresses, so it can point at a self-hosted Langfuse on a private network. Flow authors who can set it can reach any address the Kestra worker can reach, and they can send the keys there. The plugin calls Langfuse through Kestra's HTTP client, so `kestra.tasks.http.allowed-list` and `denied-list` (see the Kestra security hardening docs, "HTTP task URL filtering") can limit the reachable hosts. This applies on Kestra 2.0 and later; Kestra 1.3.x has no such check. When the keys come from [plugin defaults](https://kestra.io/docs/workflow-components/plugin-defaults), force `host` in the same defaults so a flow cannot override it. Also consider restricting who can edit flows, or run workers on a network with limited egress.

## Gotchas

- **`version` is renamed `promptVersion` on inputs.** `version` is reserved by Kestra for tasks. Outputs still use `version`.
- **Rate limits.** A `429` fails the task with the `Retry-After` value in the message. Add a `retry` on the task to wait and try again.
- **`latest` cannot be set.** Langfuse manages the `latest` label itself.
- **Langfuse Cloud removed endpoints.** `GET /api/public/traces`, `GET /api/public/traces/{id}` and `GET /api/public/v2/scores` return `410`. The plugin uses `GET /api/public/v2/observations` for traces and `GET /api/public/v3/scores` for scores, and `POST /api/public/scores` in its batch form. Older self-hosted Langfuse versions without these endpoints are not supported.
- **Traces are rebuilt from observations.** Langfuse no longer lists traces, so `traces.List`, `traces.Get` and `traces.Trigger` group observations by trace id. `fromTimestamp` and `toTimestamp` filter on the start time of the root observation of each trace.
- **Scores are ingested asynchronously.** `scores.Create` sends its own score id (random unless `scoreId` is set) and outputs it; a score can take a few seconds to appear.
- **No official SDK.** The plugin calls the REST API through Kestra's HTTP client, because the Java SDK has no trace list/get nor scores list endpoints and bypasses Kestra's HTTP client.

## Tasks

### Prompts (`io.kestra.plugin.langfuse.prompts`)

- `Get` - fetches a prompt by `name` with `label` or `promptVersion` (not both). With neither, Langfuse serves the
  `production` label. Outputs `name`, `version`, `labels`, `type`, `prompt` (a string for text prompts, a list of
  messages for chat prompts) and `config`.
- `Create` - creates a new version. `promptType` `TEXT` uses `text`, `CHAT` uses `messages`. Optional `labels`, `tags`,
  `config`, `commitMessage`. Langfuse moves a label from the previous version to the new one.
- `UpdateLabels` - replaces the labels of `promptVersion` with `labels`: the current labels are read first and the others
  are sent as `removeLabels`, because `newLabels` alone only adds.

### Traces (`io.kestra.plugin.langfuse.traces`)

- `List` - lists traces, filtered by `name`, `userId`, `sessionId`, `tags`, `fromTimestamp`, `toTimestamp`. Rows have
  `id`, `name`, `timestamp`, `userId`, `sessionId`, `tags`, `environment`, `latency` (seconds), `totalCost` (sum over
  observations) and `observationCount`. The newest `maxResults` traces are picked from their root observations, then all
  their observations are loaded, so totals are complete. `maxObservations` (default `10000`) caps each of the two
  scans. When the root scan hits it, older traces are not listed; when the load hits it, the traces that did not fit are
  missing from the output (a warning gives their number) and the totals of the last loaded ones may be incomplete.
- `Get` - fetches one trace by `traceId`: the same fields as a `List` row plus the `observations`, in the `trace`
  output. `includeInputOutput` adds observation input and output. Scores are not included, use `scores.List`.

### Scores (`io.kestra.plugin.langfuse.scores`)

- `Create` - scores a `traceId` (optionally one `observationId`). `dataType` is `NUMERIC` (default), `BOOLEAN` or
  `CATEGORICAL`; `value` must match it.
- `List` - lists scores through the v3 API, filtered by `name`, `traceId`, `observationId` (needs `traceId`), `dataType` and
  timestamps. Rows include `comment`, `metadata` and a `subject` (`kind`, `id`, `traceId`).

Both list tasks share `fetchType` (`FETCH`, `FETCH_ONE`, `STORE`), `maxResults` (default `1000`, at most `10000`)
and `pageSize` (default `50` and at most `100` for `scores.List`, default and maximum `1000` for `traces.List`, where it only sets the page size of the root scan: loading the picked traces always uses 1000), and output `size` plus `rows`, `row` or `uri`.
Prefer `STORE` for large result sets. `traces.Trigger` has `maxResults` and `fetchType` too, but accepts only `FETCH` and
`STORE` (other values would drop traces) and has no `pageSize`.

## Triggers

- `prompts.Trigger` - polls the version behind `name` and `label` (default `production`) and fires when it changes.
  The first poll only records the version. Outputs `name`, `label`, `version`, `previousVersion`.
- `traces.Trigger` - detects new traces through the root observation of each trace and fires one execution per poll
  with every trace not delivered yet, oldest first. Rows carry the root observation fields only (no cost): use
  `traces.Get` for the full trace. Langfuse only shows a trace once its root span has ended, so each poll only reads
  traces that started at least `settleDelay` ago (default `PT5M`, `PT0S` reads up to now): new traces arrive up to
  `settleDelay` late. Each poll also re-reads `overlap` (default `PT15M`) before the watermark and skips the trace ids
  already delivered, kept in the KV store (`overlap` is capped at `PT1H`), never reading before the starting point, so traces that become visible late are delivered and a trace with several
  root observations fires once. The first poll starts at `fromTimestamp`, or one `interval` before the end of its window. Each poll
  reads at most `maxObservations` root observations (default `10000`); when the cap is hit it logs a warning and
  retries on a shorter time window, and fails if even a one second window exceeds the cap. After such a cut window the
  watermark is the end of that window, not the start of the newest delivered trace. Outputs `size` plus `rows` or `uri`.

Both triggers poll every `PT1M` by default and keep their state in the namespace KV store, per flow and trigger id.
The state is written before the execution is returned: if the KV write fails, the poll fails and emits no execution, and the next poll retries it. A trace that only becomes
visible when its start time is more than `overlap` older than the newest delivered trace is not delivered.
