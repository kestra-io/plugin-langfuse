package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.AbstractLangfuseListTask;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Consumer;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List Langfuse traces",
    description = """
        Lists traces matching the filters. Langfuse Cloud removed its trace list endpoint, so traces are rebuilt from \
        observations (`/v2/observations`) grouped by trace id. Each row has `id`, `name`, `timestamp` (start of the first observation), \
        `userId`, `sessionId`, `tags`, `environment`, `latency` (seconds), `totalCost` (sum over observations) and `observationCount`. \
        `fromTimestamp` and `toTimestamp` filter on the start time of the root observation. The newest `maxResults` traces are picked \
        from their root observations first, then every observation of the picked traces is loaded in batches of 100 trace ids, so totals are complete. \
        When loading reaches `maxObservations`, a warning logs how many picked traces are missing from the output, and the totals of the last loaded traces may be incomplete. \
        Use `fetchType: STORE` for large result sets: rows are written to an Ion file in internal storage instead of the execution output."""
)
@Plugin(
    examples = {
        @Example(
            title = "List recent traces and score each one",
            full = true,
            code = """
                id: langfuse_score_recent_traces
                namespace: company.team

                tasks:
                  - id: list_traces
                    type: io.kestra.plugin.langfuse.traces.List
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    fromTimestamp: "{{ now() | dateAdd(-1, 'DAYS') }}"
                    fetchType: FETCH

                  - id: score_each
                    type: io.kestra.plugin.core.flow.ForEach
                    values: "{{ outputs.list_traces.rows }}"
                    tasks:
                      - id: score
                        type: io.kestra.plugin.langfuse.scores.Create
                        publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                        secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                        traceId: "{{ fromJson(taskrun.value).id }}"
                        name: quality
                        value: "0.9"
                """
        )
    }
)
public class List extends AbstractLangfuseListTask {
    private static final int TRACE_PAGE_SIZE = 1000;
    private static final int TRACE_BATCH_SIZE = 100;

    @Schema(title = "Name", description = "Only return traces with this name.")
    @PluginProperty(group = "processing")
    private Property<String> name;

    @Schema(title = "User id", description = "Only return traces for this user id.")
    @PluginProperty(group = "processing")
    private Property<String> userId;

    @Schema(title = "Session id", description = "Only return traces for this session id.")
    @PluginProperty(group = "processing")
    private Property<String> sessionId;

    @Schema(title = "Tags", description = "Only return traces carrying all of these tags.")
    @PluginProperty(group = "processing")
    private Property<java.util.List<String>> tags;

    @Schema(
        title = "Maximum number of observations",
        description = """
            Safety cap, from 1 to 100000, applied separately to the root observations scanned to pick the traces and to the observations loaded for the picked traces. When the load reaches it, traces are missing from the output and a warning gives their number. Defaults to `10000`."""
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<@Min(1) @Max(100000) Integer> maxObservations = Property.ofValue(10000);

    @Override
    protected String resource() {
        return "traces";
    }

    @Override
    protected String fromParameter() {
        return "fromStartTime";
    }

    @Override
    protected String toParameter() {
        return "toStartTime";
    }

    @Override
    protected Map<String, Object> filters(RunContext runContext) throws Exception {
        return TraceAggregator.filters(runContext, name, userId, sessionId, tags);
    }

    @Override
    protected int defaultPageSize() {
        return 1000;
    }

    @Override
    protected int maxPageSize() {
        return 1000;
    }

    @Override
    protected void read(LangfuseClient client, Map<String, Object> query, int pageSize, int maxResults, Consumer<Map<String, Object>> sink, RunContext runContext) throws Exception {
        var rMaxObservations = runContext.render(maxObservations).as(Integer.class).orElse(10000);

        var rootQuery = new LinkedHashMap<>(query);
        rootQuery.put("isRootObservation", true);
        rootQuery.put("fields", "core");
        var traceIds = new LinkedHashSet<String>();
        var rootsTruncated = TraceAggregator.scan(client, rootQuery, Math.min(pageSize, rMaxObservations), rMaxObservations, "traces", root -> {
            var traceId = root.get("traceId");
            if (traceId == null) {
                return true;
            }
            if (traceIds.size() >= maxResults && !traceIds.contains(String.valueOf(traceId))) {
                return false;
            }
            traceIds.add(String.valueOf(traceId));
            return true;
        });
        if (rootsTruncated) {
            runContext.logger().warn("Stopped after {} root observations (maxObservations): older traces were not listed.", rMaxObservations);
        }

        var aggregator = new TraceAggregator();
        var remaining = rMaxObservations;
        var truncated = false;
        var ids = new ArrayList<>(traceIds);
        for (var start = 0; start < ids.size() && remaining > 0 && !truncated; start += TRACE_BATCH_SIZE) {
            var batch = ids.subList(start, Math.min(start + TRACE_BATCH_SIZE, ids.size()));
            var loaded = new int[1];
            truncated = TraceAggregator.scan(client, Map.of("filter", traceIdFilter(batch), "fields", TraceAggregator.FIELDS), TRACE_PAGE_SIZE, remaining, "traces", observation -> {
                loaded[0]++;
                aggregator.add(observation);
                return true;
            });
            remaining -= loaded[0];
        }
        var loadedTraces = aggregator.traces();
        var missing = ids.size() - loadedTraces.size();
        if (truncated || missing > 0) {
            runContext.logger().warn("Reached maxObservations ({}) while loading traces: {} of {} traces are missing from the output and the totals of the last loaded traces may be incomplete.", rMaxObservations, missing, ids.size());
        }
        loadedTraces.forEach(trace -> sink.accept(trace.data()));
    }

    private static String traceIdFilter(java.util.List<String> traceIds) {
        try {
            return JacksonMapper.ofJson().writeValueAsString(java.util.List.of(Map.of("type", "stringOptions", "column", "traceId", "operator", "any of", "value", traceIds)));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to build the Langfuse trace id filter: " + e.getMessage(), e);
        }
    }
}
