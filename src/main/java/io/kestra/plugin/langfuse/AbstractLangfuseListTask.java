package io.kestra.plugin.langfuse;

import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractLangfuseListTask extends AbstractLangfuseTask implements RunnableTask<FetchOutput> {
    @Schema(
        title = "Fetch type",
        description = """
            `FETCH_ONE` outputs the first matching row, `FETCH` outputs every matching row (up to `maxResults`), \
            `STORE` writes every matching row (up to `maxResults`) to an Ion file in internal storage. Defaults to `FETCH`."""
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    protected Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Schema(
        title = "Maximum number of results",
        description = "Stops once this many rows have been read, from 1 to 10000. Defaults to `1000`."
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    protected Property<@Min(1) @Max(10000) Integer> maxResults = Property.ofValue(1000);

    @Schema(
        title = "Page size",
        description = "Number of items requested per API call, from 1 to 1000. Defaults to `50` for scores and `1000` for traces. Scores accept at most `100`; a larger value is lowered to `100`."
    )
    @PluginProperty(group = "processing")
    protected Property<@Min(1) @Max(1000) Integer> pageSize;

    @Schema(
        title = "From timestamp",
        description = """
            Only return rows created at or after this ISO-8601 instant, for example `2025-01-01T00:00:00Z`."""
    )
    @PluginProperty(group = "processing")
    protected Property<Instant> fromTimestamp;

    @Schema(title = "To timestamp", description = "Only return rows created before this ISO-8601 instant.")
    @PluginProperty(group = "processing")
    protected Property<Instant> toTimestamp;

    protected int defaultPageSize() {
        return 50;
    }

    protected int maxPageSize() {
        return 100;
    }

    protected abstract String resource();

    protected abstract String fromParameter();

    protected abstract String toParameter();

    protected abstract Map<String, Object> filters(RunContext runContext) throws Exception;

    /** Reads at most {@code maxResults} rows with the given filters and passes each one to {@code sink}. */
    protected abstract void read(LangfuseClient client, Map<String, Object> query, int pageSize, int maxResults, Consumer<Map<String, Object>> sink, RunContext runContext) throws Exception;

    @Override
    public FetchOutput run(RunContext runContext) throws Exception {
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rMaxResults = rFetchType == FetchType.FETCH_ONE ? 1 : runContext.render(maxResults).as(Integer.class).orElse(1000);
        var rPageSize = Math.min(Math.min(runContext.render(pageSize).as(Integer.class).orElse(defaultPageSize()), maxPageSize()), rMaxResults);

        var query = new LinkedHashMap<>(filters(runContext));
        runContext.render(fromTimestamp).as(Instant.class).ifPresent(value -> query.put(fromParameter(), value.toString()));
        runContext.render(toTimestamp).as(Instant.class).ifPresent(value -> query.put(toParameter(), value.toString()));

        runContext.logger().info("Listing Langfuse {}", resource());

        try (var client = LangfuseClient.create(runContext, this); var collector = new FetchCollector(runContext, rFetchType)) {
            read(client, query, rPageSize, rMaxResults, collector::add, runContext);
            return collector.output();
        }
    }
}
