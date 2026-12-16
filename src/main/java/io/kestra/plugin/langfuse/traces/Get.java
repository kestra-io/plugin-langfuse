package io.kestra.plugin.langfuse.traces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.AbstractLangfuseTask;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a Langfuse trace",
    description = "Fetches one trace by id, including its observations, scores, total cost and latency."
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
                    message: "Trace cost: {{ outputs.get_trace.trace.totalCost }}, latency: {{ outputs.get_trace.trace.latency }}"
                """
        )
    }
)
public class Get extends AbstractLangfuseTask implements RunnableTask<Get.Output> {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();

    @Schema(title = "Trace id", description = "Id of the trace to fetch.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> traceId;

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rTraceId = runContext.render(traceId).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("traceId is required to fetch a Langfuse trace."));

        runContext.logger().info("Fetching Langfuse trace '{}'", rTraceId);
        try (var client = LangfuseClient.create(runContext, this)) {
            var body = client.get("/traces/" + LangfuseClient.encode(rTraceId), Map.of(), "trace '" + rTraceId + "'");
            return Output.builder()
                .trace(MAPPER.convertValue(body, new TypeReference<Map<String, Object>>() {}))
                .build();
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "Trace",
            description = "The full trace as returned by Langfuse, including `observations`, `scores`, `totalCost`, `latency` and `htmlPath`."
        )
        private final Map<String, Object> trace;
    }
}
