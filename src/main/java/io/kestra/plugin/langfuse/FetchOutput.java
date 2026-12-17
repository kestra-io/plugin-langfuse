package io.kestra.plugin.langfuse;

import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.net.URI;
import java.util.List;
import java.util.Map;

@Builder
@Getter
public class FetchOutput implements Output {
    @Schema(title = "Number of rows fetched")
    private final Long size;

    @Schema(title = "Fetched rows", description = "Populated only when `fetchType` is `FETCH`.")
    private final List<Map<String, Object>> rows;

    @Schema(title = "First fetched row", description = "Populated only when `fetchType` is `FETCH_ONE`.")
    private final Map<String, Object> row;

    @Schema(
        title = "Stored rows URI",
        description = """
            Internal storage URI of an Ion file with one row per record. Populated only when `fetchType` is `STORE`."""
    )
    private final URI uri;
}
