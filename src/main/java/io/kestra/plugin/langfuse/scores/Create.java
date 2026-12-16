package io.kestra.plugin.langfuse.scores;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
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

import java.util.LinkedHashMap;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a Langfuse score",
    description = """
        Attaches an evaluation score to a trace, or to one observation of a trace when `observationId` is set. \
        `dataType` decides how `value` is read: `NUMERIC` expects a number, `BOOLEAN` expects `true`, `false`, `1` or `0`, \
        `CATEGORICAL` expects a string."""
)
@Plugin(
    examples = {
        @Example(
            title = "Score a trace",
            full = true,
            code = """
                id: langfuse_create_score
                namespace: company.team

                tasks:
                  - id: create_score
                    type: io.kestra.plugin.langfuse.scores.Create
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    traceId: 7a8c1f0e2b3d4c5a6b7c8d9e0f1a2b3c
                    name: quality
                    value: "0.9"
                    comment: Answer matched the reference
                """
        )
    }
)
public class Create extends AbstractLangfuseTask implements RunnableTask<Create.Output> {
    public enum DataType {
        NUMERIC,
        CATEGORICAL,
        BOOLEAN
    }

    @Schema(title = "Trace id", description = "Id of the trace to score.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> traceId;

    @Schema(title = "Observation id", description = "Optional id of an observation inside the trace. When set, the score targets that observation.")
    @PluginProperty(group = "main")
    private Property<String> observationId;

    @Schema(title = "Score name", description = "Name of the score, for example `quality`.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Value", description = "Score value, read according to `dataType`. For example `0.9`, `true` or `helpful`.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> value;

    @Schema(title = "Data type", description = "`NUMERIC`, `CATEGORICAL` or `BOOLEAN`. Defaults to `NUMERIC`.")
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<DataType> dataType = Property.ofValue(DataType.NUMERIC);

    @Schema(title = "Comment", description = "Optional free-text comment stored with the score.")
    @PluginProperty(group = "advanced")
    private Property<String> comment;

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rTraceId = runContext.render(traceId).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("traceId is required to create a Langfuse score."));
        var rName = runContext.render(name).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("name is required to create a Langfuse score."));
        var rValue = runContext.render(value).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("value is required to create a Langfuse score."));
        var rDataType = runContext.render(dataType).as(DataType.class).orElse(DataType.NUMERIC);

        var body = new LinkedHashMap<String, Object>();
        body.put("traceId", rTraceId);
        body.put("name", rName);
        body.put("dataType", rDataType.name());
        body.put("value", typedValue(rValue, rDataType));
        runContext.render(observationId).as(String.class).ifPresent(id -> body.put("observationId", id));
        runContext.render(comment).as(String.class).ifPresent(text -> body.put("comment", text));

        runContext.logger().info("Creating Langfuse score '{}' on trace '{}'", rName, rTraceId);
        try (var client = LangfuseClient.create(runContext, this)) {
            var response = client.post("/scores", body, "score '" + rName + "' on trace '" + rTraceId + "'");
            return Output.builder().scoreId(response.path("id").asText(null)).build();
        }
    }

    private static Object typedValue(String raw, DataType type) {
        return switch (type) {
            case NUMERIC -> {
                try {
                    yield Double.parseDouble(raw.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Score value '" + raw + "' is not a number but dataType is NUMERIC. Use a number such as 0.9, or set dataType to CATEGORICAL or BOOLEAN.", e);
                }
            }
            case BOOLEAN -> switch (raw.trim().toLowerCase()) {
                case "true", "1" -> 1;
                case "false", "0" -> 0;
                default -> throw new IllegalArgumentException("Score value '" + raw + "' is not a boolean but dataType is BOOLEAN. Use true, false, 1 or 0.");
            };
            case CATEGORICAL -> raw;
        };
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Score id", description = "Id of the created score.")
        private final String scoreId;
    }
}
