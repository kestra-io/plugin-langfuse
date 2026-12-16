package io.kestra.plugin.langfuse.traces;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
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

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
        The watermark (timestamp of the newest delivered trace and the ids delivered at that timestamp) is stored in the \
        namespace KV store, per flow and trigger, so a trace is never delivered twice. \
        The first poll starts at `fromTimestamp` when set, otherwise at the start of the polling interval before now. \
        Traces ingested late with a timestamp older than the watermark are not delivered. \
        If the KV write fails after an execution is emitted, the next poll may emit one duplicate."""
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

    @Schema(title = "Name", description = "Only deliver traces with this name.")
    @PluginProperty(group = "processing")
    private Property<String> name;

    @Schema(title = "User id", description = "Only deliver traces for this user id.")
    @PluginProperty(group = "processing")
    private Property<String> userId;

    @Schema(title = "Session id", description = "Only deliver traces for this session id.")
    @PluginProperty(group = "processing")
    private Property<String> sessionId;

    @Schema(title = "Tags", description = "Only deliver traces carrying all of these tags.")
    @PluginProperty(group = "processing")
    private Property<List<String>> tags;

    @Schema(title = "Initial from timestamp", description = "ISO-8601 instant the first poll starts from. Ignored once a watermark exists. Defaults to now minus the polling interval.")
    @PluginProperty(group = "advanced")
    private Property<Instant> fromTimestamp;

    @Schema(
        title = "Fetch type",
        description = "`FETCH` puts the new traces in the trigger output, `STORE` writes them to an Ion file in internal storage. Defaults to `FETCH`."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Schema(title = "Maximum number of traces per poll", description = "Traces beyond this cap are delivered by the next polls. Defaults to `1000`.")
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<@Min(1) @Max(10000) Integer> maxResults = Property.ofValue(1000);

    @Override
    public Optional<Execution> evaluate(ConditionContext conditionContext, TriggerContext context) throws Exception {
        var runContext = conditionContext.getRunContext();
        var logger = runContext.logger();
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rMaxResults = runContext.render(maxResults).as(Integer.class).orElse(1000);

        var key = stateKey("traces", context.getFlowId());
        var watermark = readState(runContext, context.getNamespace(), key).map(this::parseWatermark).orElse(null);
        var from = watermark != null
            ? watermark.getTimestamp()
            : runContext.render(fromTimestamp).as(Instant.class).orElseGet(() -> Instant.now().minus(interval));

        var query = new LinkedHashMap<>(TraceAggregator.filters(runContext, name, userId, sessionId, tags));
        query.put("fromStartTime", from.toString());
        query.put("isRootObservation", true);
        query.put("fields", "core,basic,metrics,trace_context");

        var newest = new AtomicReference<>(from);
        var newestIds = new HashSet<String>(watermark != null ? watermark.getBoundaryIds() : Set.of());
        var delivered = 0L;
        FetchOutput output;

        try (var client = LangfuseClient.create(runContext, this); var collector = new FetchCollector(runContext, rFetchType)) {
            var aggregator = new TraceAggregator();
            client.walk("/v2/observations", query, 1000, Long.MAX_VALUE, "traces", observation -> {
                aggregator.add(observation);
                return true;
            });

            var pending = aggregator.traces().reversed().stream()
                .filter(trace -> trace.timestamp() != null)
                .filter(trace -> !trace.timestamp().isBefore(from))
                .filter(trace -> watermark == null || !trace.timestamp().equals(watermark.getTimestamp()) || !watermark.getBoundaryIds().contains(trace.id()))
                .limit(rMaxResults)
                .toList();
            for (var trace : pending) {
                if (trace.timestamp().isAfter(newest.get())) {
                    newest.set(trace.timestamp());
                    newestIds.clear();
                }
                newestIds.add(trace.id());
                collector.add(trace.data());
                delivered++;
            }
            output = collector.output();
        }

        var next = new Watermark(newest.get(), newestIds);
        if (delivered == 0) {
            if (watermark == null) {
                writeState(runContext, context.getNamespace(), key, serialize(next));
            }
            return Optional.empty();
        }

        logger.info("{} new Langfuse trace(s) up to {}", delivered, newest.get());
        var execution = TriggerService.generateExecution(this, conditionContext, context, output);
        writeState(runContext, context.getNamespace(), key, serialize(next));
        return Optional.of(execution);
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
    private static class Watermark {
        private Instant timestamp;
        private Set<String> boundaryIds;
    }
}
