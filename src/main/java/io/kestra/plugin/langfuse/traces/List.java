package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.langfuse.AbstractLangfuseListTask;
import io.swagger.v3.oas.annotations.media.Schema;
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
    title = "List Langfuse traces",
    description = """
        Lists traces matching the filters, newest first, paging until `maxResults` or the end of the results. \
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

    @Override
    protected String path() {
        return "/traces";
    }

    @Override
    protected String resource() {
        return "traces";
    }

    @Override
    protected Map<String, Object> filters(RunContext runContext) throws Exception {
        return TraceFilters.of(runContext, name, userId, sessionId, tags);
    }
}
