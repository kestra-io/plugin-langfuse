package io.kestra.plugin.langfuse.traces;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerOutput;
import io.kestra.core.models.triggers.TriggerService;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.AbstractLangfuseTrigger;
import io.kestra.plugin.langfuse.FetchCollector;
import io.kestra.plugin.langfuse.FetchOutput;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Trigger a flow on new Langfuse traces",
    description = """
        Polls traces oldest first and starts one execution per poll carrying every trace not delivered yet. \
        Langfuse Cloud removed its trace list endpoint, so new traces are detected through the root observation of each trace \
        (`/v2/observations`, `isRootObservation`). Rows have `id`, `name`, `timestamp`, `userId`, `sessionId`, `tags`, `environment` and `latency` \
        of the root observation; they carry no cost, use `traces.Get` for the full trace. \
        The watermark (timestamp of the newest delivered trace), the starting point and the ids delivered within the last `overlap` before the watermark \
        (with the latest root start seen for each) are stored in the namespace KV store, per flow and trigger, so a trace is not delivered twice as long as its roots become visible within the `overlap`. \
        Each poll re-reads the `overlap` before the watermark, never going back before the starting point or before the overlap the previous poll used, and delivers the traces it did not deliver yet, \
        so a trace that became visible after a later-starting one was delivered is still picked up. \
        Each poll reads root observations that started between the watermark and `settleDelay` before now, at most `maxObservations`; \
        when that cap is hit the poll retries on a shorter window, and the watermark then moves to the end of that window instead of the newest delivered trace. \
        Langfuse only shows a trace once its root span ended, so traces arrive up to `settleDelay` late. A trace that only becomes visible \
        when its start time is more than `overlap` older than the newest delivered trace is not delivered. \
        When a poll hits `maxObservations` the overlap is dropped for that poll. \
        The first poll starts at `fromTimestamp` when set, otherwise one polling interval before the end of its window. \
        The state is written before the execution is returned: if the KV write fails, the poll fails and emits no execution, and the next poll retries it."""
)
@Plugin(
    examples = {
        @Example(
            title = "Log every batch of new traces",
            full = true,
            code = """
                id: langfuse_new_traces
                namespace: company.team

                tasks:
                  - id: log_traces
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ trigger.size }} new traces"

                triggers:
                  - id: trace_watcher
                    type: io.kestra.plugin.langfuse.traces.Trigger
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-chat
                    interval: PT5M
                """
        )
    }
)
public class Trigger extends AbstractLangfuseTrigger implements TriggerOutput<FetchOutput> {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final Duration DEFAULT_OVERLAP = Duration.ofMinutes(15);
    private static final Duration MAX_OVERLAP = Duration.ofHours(1);

    @Schema(
        title = "Name",
        description = """
            Only deliver traces with this name."""
    )
    @PluginProperty(group = "processing")
    private Property<String> name;

    @Schema(
        title = "User id",
        description = """
            Only deliver traces for this user id."""
    )
    @PluginProperty(group = "processing")
    private Property<String> userId;

    @Schema(
        title = "Session id",
        description = """
            Only deliver traces for this session id."""
    )
    @PluginProperty(group = "processing")
    private Property<String> sessionId;

    @Schema(
        title = "Tags",
        description = """
            Only deliver traces carrying all of these tags."""
    )
    @PluginProperty(group = "processing")
    private Property<List<String>> tags;

    @Schema(
        title = "Initial from timestamp",
        description = """
            ISO-8601 instant the first poll starts from. Ignored once a watermark exists. Defaults to now minus the polling interval."""
    )
    @PluginProperty(group = "advanced")
    private Property<Instant> fromTimestamp;

    @Schema(
        title = "Fetch type",
        description = """
            `FETCH` puts the new traces in the trigger output, `STORE` writes them to an Ion file in internal storage. `FETCH_ONE` and `NONE` are rejected because they would drop traces the watermark has already passed. Defaults to `FETCH`."""
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Schema(
        title = "Maximum number of traces per poll",
        description = """
            Traces beyond this cap, from 1 to 10000, are delivered by the next polls. Defaults to `1000`."""
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<@Min(1) @Max(10000) Integer> maxResults = Property.ofValue(1000);

    @Schema(
        title = "Settle delay",
        description = """
            Langfuse only shows a trace once its root span has ended, so a trace that is still running is invisible to a poll. \
            Each poll only reads traces that started at least this long ago, which gives running traces time to end. \
            New traces are delivered up to this long late, and a trace that runs longer than this is still picked up through \
            the `overlap` re-read. Use `PT0S` to read up to now. Defaults to `PT5M`."""
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Duration> settleDelay = Property.ofValue(Duration.ofMinutes(5));

    @Schema(
        title = "Overlap",
        description = """
            Each poll re-reads root observations from this long before the watermark and skips the traces already delivered, so traces that become visible late \
            (Langfuse documents ingestion delays up to 15 minutes) are not lost and a trace with several root observations is delivered once. \
            The ids delivered within twice this window are kept in the KV store, so it is capped at `PT1H`. Raising it does not re-read traces older than the previous overlap. Use `PT0S` to disable it. Defaults to `PT15M`."""
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<Duration> overlap = Property.ofValue(DEFAULT_OVERLAP);

    @Schema(
        title = "Maximum number of observations per poll",
        description = """
            Safety cap on the root observations read per poll, from 1 to 100000. When it is reached, a warning is logged and the \
            poll retries on a shorter time window, so no trace is skipped. Fails if even the shortest window exceeds the cap. Defaults to `10000`."""
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<@Min(1) @Max(100000) Integer> maxObservations = Property.ofValue(10000);

    @Override
    public Optional<Execution> evaluate(ConditionContext conditionContext, TriggerContext context) throws Exception {
        var runContext = conditionContext.getRunContext();
        var logger = runContext.logger();
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        if (rFetchType != FetchType.FETCH && rFetchType != FetchType.STORE) {
            throw new IllegalArgumentException("traces.Trigger supports fetchType FETCH or STORE, got " + rFetchType + ": other values would drop traces that the watermark has already passed.");
        }
        var rMaxResults = runContext.render(maxResults).as(Integer.class).orElse(1000);
        var rMaxObservations = runContext.render(maxObservations).as(Integer.class).orElse(10000);
        var rSettleDelay = runContext.render(settleDelay).as(Duration.class).orElse(Duration.ofMinutes(5));
        if (rSettleDelay.isNegative()) {
            throw new IllegalArgumentException("settleDelay must not be negative, got " + rSettleDelay + ".");
        }
        var rOverlap = runContext.render(overlap).as(Duration.class).orElse(DEFAULT_OVERLAP);
        if (rOverlap.isNegative()) {
            throw new IllegalArgumentException("overlap must not be negative, got " + rOverlap + ".");
        }
        if (rOverlap.compareTo(MAX_OVERLAP) > 0) {
            throw new IllegalArgumentException("overlap must not exceed " + MAX_OVERLAP + ", got " + rOverlap + ": every trace id in twice the window is kept in the KV store.");
        }

        var key = stateKey("traces", context.getFlowId());
        var watermark = readState(runContext, context.getNamespace(), key).map(this::parseWatermark).orElse(null);
        // Langfuse compares start times in milliseconds: keep every bound on a millisecond so a trace at the bound is never lost between two windows.
        var settledNow = Instant.now().minus(rSettleDelay).truncatedTo(ChronoUnit.MILLIS);
        var from = watermark != null
            ? watermark.getTimestamp()
            : runContext.render(fromTimestamp).as(Instant.class).orElseGet(() -> settledNow.minus(interval).truncatedTo(ChronoUnit.MILLIS));
        if (!from.isBefore(settledNow)) {
            return Optional.empty();
        }
        var floor = watermark != null ? watermark.getFloor() : from;
        var scanFrom = watermark != null ? from.minus(rOverlap).truncatedTo(ChronoUnit.MILLIS) : from;
        if (floor != null && scanFrom.isBefore(floor)) {
            scanFrom = floor;
        }

        var query = new LinkedHashMap<>(TraceAggregator.filters(runContext, name, userId, sessionId, tags));
        query.put("isRootObservation", true);
        query.put("fields", "core,basic,metrics,trace_context");

        var windowEnd = settledNow;
        var windowCut = false;

        var newest = new AtomicReference<>(from);
        var deliveredIds = deliveredIds(watermark);
        var idsBefore = new HashMap<>(deliveredIds);
        TraceAggregator aggregator;

        try (var client = LangfuseClient.create(runContext, this)) {
            while (true) {
                query.put("fromStartTime", scanFrom.toString());
                query.put("toStartTime", windowEnd.toString());
                aggregator = new TraceAggregator();
                var scanned = aggregator;
                var truncated = TraceAggregator.scan(client, query, 1000, rMaxObservations, "traces", observation -> {
                    scanned.add(observation);
                    return true;
                });
                if (!truncated) {
                    break;
                }
                if (scanFrom.isBefore(from)) {
                    logger.warn("Reached maxObservations ({}) while re-reading the overlap: retrying from the watermark {}.", rMaxObservations, from);
                    scanFrom = from;
                    continue;
                }
                // The cap cut the scan, so the view of the window is partial: retry on a half window rather than guess.
                var halved = from.plus(Duration.between(from, windowEnd).dividedBy(2)).truncatedTo(ChronoUnit.MILLIS);
                if (Duration.between(from, halved).compareTo(Duration.ofSeconds(1)) < 0) {
                    throw new IllegalStateException("More than " + rMaxObservations + " Langfuse root observations start within one second after " + from + ". Raise maxObservations.");
                }
                logger.warn("Reached maxObservations ({}) while polling traces up to {}: retrying on a shorter window ending at {}.", rMaxObservations, windowEnd, halved);
                windowEnd = halved;
                windowCut = true;
            }
        }

        var readFrom = scanFrom;
        var traces = aggregator.traces().reversed().stream().filter(trace -> trace.timestamp() != null).toList();
        // A trace with several roots keeps its latest root start, so the window cannot start between two roots and fire it again.
        traces.forEach(trace -> deliveredIds.computeIfPresent(trace.id(), (id, seen) -> trace.latestStart().isAfter(seen) ? trace.latestStart() : seen));
        var eligible = traces.stream()
            .filter(trace -> !trace.timestamp().isBefore(readFrom))
            .filter(trace -> !deliveredIds.containsKey(trace.id()))
            .toList();
        var limitedByMaxResults = eligible.size() > rMaxResults;
        var toDeliver = eligible.stream().limit(rMaxResults).toList();
        for (var trace : toDeliver) {
            if (trace.timestamp().isAfter(newest.get())) {
                newest.set(trace.timestamp());
            }
            deliveredIds.put(trace.id(), trace.latestStart());
        }

        // A fully scanned shorter window with every trace delivered can move the watermark to its end: nothing earlier is left.
        var nextTimestamp = windowCut && !limitedByMaxResults ? windowEnd : newest.get();
        // Ids are kept for twice the overlap: a root that shows up late moves its trace's latest start forward, and the trace must still be known
        // when the next poll re-reads that root.
        var keepFrom = nextTimestamp.minus(rOverlap.multipliedBy(2));
        deliveredIds.values().removeIf(timestamp -> timestamp.isBefore(keepFrom));
        // The floor follows the overlap, so raising `overlap` later cannot re-read traces older than what the previous overlap covered.
        var nextFloor = floor.isBefore(nextTimestamp.minus(rOverlap)) ? nextTimestamp.minus(rOverlap) : floor;
        var next = new Watermark(nextTimestamp, nextFloor, deliveredIds);
        if (toDeliver.isEmpty()) {
            if (watermark == null || windowCut || !deliveredIds.equals(idsBefore)) {
                writeState(runContext, context.getNamespace(), key, serialize(next));
            }
            return Optional.empty();
        }

        FetchOutput output;
        try (var collector = new FetchCollector(runContext, rFetchType)) {
            for (var trace : toDeliver) {
                collector.add(trace.data());
            }
            output = collector.output();
        }

        logger.info("{} new Langfuse trace(s) up to {}", toDeliver.size(), newest.get());
        var execution = TriggerService.generateExecution(this, conditionContext, context, output);
        writeState(runContext, context.getNamespace(), key, serialize(next));
        return Optional.of(execution);
    }

    private static Map<String, Instant> deliveredIds(Watermark watermark) {
        var ids = new HashMap<String, Instant>();
        if (watermark != null && watermark.getDelivered() != null) {
            ids.putAll(watermark.getDelivered());
        }
        return ids;
    }

    private String serialize(Watermark watermark) {
        try {
            return MAPPER.writeValueAsString(watermark);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize the Langfuse trace watermark: " + e.getMessage(), e);
        }
    }

    private Watermark parseWatermark(String raw) {
        try {
            return MAPPER.readValue(raw, Watermark.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unparseable Langfuse trace watermark '" + raw + "'; refusing to treat it as a first poll: " + e.getMessage(), e);
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private static class Watermark {
        private Instant timestamp;
        private Instant floor;
        private Map<String, Instant> delivered;
    }
}
