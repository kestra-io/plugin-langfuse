package io.kestra.plugin.langfuse.scores;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.langfuse.AbstractLangfuseListTask;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List Langfuse scores",
    description = """
        Lists scores matching the filters through the v3 scores API (Langfuse Cloud removed v2), paging until `maxResults` or the end of the results. \
        Each row has the score fields plus `comment`, `metadata` and a `subject` (`kind`, `id`, `traceId`). \
        Use `fetchType: STORE` for large result sets."""
)
@Plugin(
    examples = {
        @Example(
            title = "List the quality scores of a day",
            full = true,
            code = """
                id: langfuse_list_scores
                namespace: company.team

                tasks:
                  - id: list_scores
                    type: io.kestra.plugin.langfuse.scores.List
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: quality
                    fromTimestamp: "2025-01-01T00:00:00Z"
                    toTimestamp: "2025-01-02T00:00:00Z"
                    fetchType: STORE
                """
        )
    }
)
public class List extends AbstractLangfuseListTask {
    @Schema(title = "Score name", description = "Only return scores with this name.")
    @PluginProperty(group = "processing")
    private Property<String> name;

    @Schema(title = "Trace id", description = "Only return scores attached to this trace.")
    @PluginProperty(group = "processing")
    private Property<String> traceId;

    @Schema(title = "Observation id", description = "Only return scores attached to this observation. Requires `traceId`.")
    @PluginProperty(group = "processing")
    private Property<String> observationId;

    @Schema(title = "Data type", description = "Only return scores of this data type: `NUMERIC`, `CATEGORICAL` or `BOOLEAN`.")
    @PluginProperty(group = "processing")
    private Property<Create.DataType> dataType;

    @Override
    protected String resource() {
        return "scores";
    }

    @Override
    protected String fromParameter() {
        return "fromTimestamp";
    }

    @Override
    protected String toParameter() {
        return "toTimestamp";
    }

    @Override
    protected Map<String, Object> filters(RunContext runContext) throws Exception {
        var filters = new LinkedHashMap<String, Object>();
        filters.put("fields", "details,subject");
        runContext.render(name).as(String.class).ifPresent(value -> filters.put("name", value));
        runContext.render(traceId).as(String.class).ifPresent(value -> filters.put("traceId", value));
        runContext.render(observationId).as(String.class).ifPresent(value -> filters.put("observationId", value));
        runContext.render(dataType).as(Create.DataType.class).ifPresent(value -> filters.put("dataType", value.name()));
        if (filters.containsKey("observationId") && !filters.containsKey("traceId")) {
            throw new IllegalArgumentException("'observationId' requires 'traceId': Langfuse observation ids are scoped to a trace.");
        }
        return filters;
    }

    @Override
    protected void read(LangfuseClient client, Map<String, Object> query, int pageSize, int maxResults, Consumer<Map<String, Object>> sink, RunContext runContext) {
        client.walk("/v3/scores", query, pageSize, maxResults, resource(), row -> {
            sink.accept(row);
            return true;
        });
    }
}
