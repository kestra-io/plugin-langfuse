package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class TraceFilters {
    private TraceFilters() {
    }

    static Map<String, Object> of(RunContext runContext, Property<String> name, Property<String> userId, Property<String> sessionId, Property<List<String>> tags) throws Exception {
        var filters = new LinkedHashMap<String, Object>();
        runContext.render(name).as(String.class).ifPresent(value -> filters.put("name", value));
        runContext.render(userId).as(String.class).ifPresent(value -> filters.put("userId", value));
        runContext.render(sessionId).as(String.class).ifPresent(value -> filters.put("sessionId", value));
        var rTags = runContext.render(tags).asList(String.class);
        if (!rTags.isEmpty()) {
            filters.put("tags", rTags);
        }
        return filters;
    }
}
