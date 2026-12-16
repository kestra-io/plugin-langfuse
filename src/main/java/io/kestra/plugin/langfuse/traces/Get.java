package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.langfuse.AbstractLangfuseTask;
import io.kestra.plugin.langfuse.LangfuseApiException;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a Langfuse trace",
    description = """
        Fetches one trace by id. Langfuse Cloud removed its trace endpoint, so the trace is rebuilt from its observations \
        (`/v2/observations`): the `trace` output has `id`, `name`, `timestamp`, `userId`, `sessionId`, `tags`, `environment`, \
        `latency` (seconds), `totalCost` (sum over observations), `observationCount` and the `observations` list. \
        Scores are not included, use `scores.List` with `traceId`. \
        At most 10000 observations are read; a warning is logged and the totals are partial when the trace has more. \
        The observations are part of the task output, so a large trace can make it big, especially with `includeInputOutput`."""
)
@Plugin(
    examples = {
        @Example(
            title = "Fetch a trace and log its cost",
            full = true,
            code = """
                id: langfuse_get_trace
                namespace: company.team

                inputs:
                  - id: trace_id
                    type: STRING

                tasks:
                  - id: get_trace
                    type: io.kestra.plugin.langfuse.traces.Get
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    traceId: "{{ inputs.trace_id }}"

                  - id: log_cost
                    type: io.kestra.plugin.core.log.Log
                    message: "Trace cost: {{ outputs.get_trace.trace.totalCost }}, latency: {{ outputs.get_trace.trace.latency }}s"
                """
        )
    }
)
public class Get extends AbstractLangfuseTask implements RunnableTask<Get.Output> {
    private static final int MAX_OBSERVATIONS = 10000;

    @Schema(title = "Trace id", description = "Id of the trace to fetch.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> traceId;

    @Schema(
        title = "Include input and output",
        description = """
            Add the `input` and `output` of every observation to the output. This can make the output very large for long traces. Defaults to `false`."""
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<Boolean> includeInputOutput = Property.ofValue(false);

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rTraceId = runContext.render(traceId).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("traceId is required to fetch a Langfuse trace."));

        runContext.logger().info("Fetching Langfuse trace '{}'", rTraceId);
        var fields = TraceAggregator.FIELDS + ",time,model,prompt" + (runContext.render(includeInputOutput).as(Boolean.class).orElse(false) ? ",io" : "");
        var query = Map.<String, Object>of("traceId", rTraceId, "fields", fields);

        try (var client = LangfuseClient.create(runContext, this)) {
            var aggregator = new TraceAggregator();
            var observations = new ArrayList<Map<String, Object>>();
            var truncated = TraceAggregator.scan(client, query, 1000, MAX_OBSERVATIONS, "trace '" + rTraceId + "'", observation -> {
                aggregator.add(observation);
                observations.add(observation);
                return true;
            });
            if (truncated) {
                runContext.logger().warn("Trace '{}' has more than {} observations: only the first {} are returned and the totals are partial.", rTraceId, MAX_OBSERVATIONS, MAX_OBSERVATIONS);
            }
            if (observations.isEmpty()) {
                throw new LangfuseApiException("Langfuse could not find trace '" + rTraceId + "': it has no observations. Check the trace id, that the keys belong to the right project, and that the trace was ingested.", 404);
            }
            var trace = new LinkedHashMap<>(aggregator.traces().getFirst().data());
            trace.put("observations", observations);
            return Output.builder().trace(trace).build();
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "Trace",
            description = """
                The trace rebuilt from its observations, with `observations` holding the raw observation objects."""
        )
        private final Map<String, Object> trace;
    }
}
