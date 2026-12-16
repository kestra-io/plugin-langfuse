package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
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
        `fromTimestamp` and `toTimestamp` filter on observation start time. When more traces match than `maxResults`, or the scan \
        reaches `maxObservations`, the totals of the traces at the boundary may be incomplete. \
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
            Safety cap on the observations scanned to build the traces, from 1 to 100000. A warning is logged when it is reached. Defaults to `10000`."""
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
    protected void read(LangfuseClient client, Map<String, Object> query, int pageSize, int maxResults, Consumer<Map<String, Object>> sink, RunContext runContext) throws Exception {
        var rMaxObservations = runContext.render(maxObservations).as(Integer.class).orElse(10000);
        var aggregator = new TraceAggregator();
        var truncated = TraceAggregator.scan(client, query, Math.min(runContext.render(this.pageSize).as(Integer.class).orElse(50), rMaxObservations), rMaxObservations, "traces", observation -> {
            if (aggregator.size() >= maxResults && !aggregator.contains(observation)) {
                return false;
            }
            aggregator.add(observation);
            return true;
        });
        if (truncated) {
            runContext.logger().warn("Stopped after {} observations (maxObservations): totals of the traces at the boundary may be incomplete.", rMaxObservations);
        }
        aggregator.traces().stream().limit(maxResults).forEach(trace -> sink.accept(trace.data()));
    }
}
