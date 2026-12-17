package io.kestra.plugin.langfuse.traces;

import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.LangfuseClient;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Langfuse Cloud removed the trace endpoints, so a trace is rebuilt from its observations
 * (`GET /v2/observations`), grouped by `traceId`.
 */
final class TraceAggregator {
    static final String FIELDS = "core,basic,usage,metrics,trace_context";

    record Trace(String id, Instant timestamp, Instant latestStart, Map<String, Object> data) {
    }

    private static final class State {
        private String name;
        private String rootName;
        private Object userId;
        private Object sessionId;
        private Object tags;
        private Object environment;
        private Instant start;
        private Instant latestStart;
        private Instant end;
        private double cost;
        private boolean hasCost;
        private int count;
    }

    private final Map<String, State> traces = new LinkedHashMap<>();

    void add(Map<String, Object> observation) {
        var traceId = observation.get("traceId");
        if (traceId == null) {
            return;
        }
        var state = traces.computeIfAbsent(String.valueOf(traceId), key -> new State());
        state.count++;
        if (observation.get("traceName") != null) {
            state.name = String.valueOf(observation.get("traceName"));
        }
        if (Boolean.TRUE.equals(observation.get("isRootObservation")) && observation.get("name") != null) {
            state.rootName = String.valueOf(observation.get("name"));
        }
        state.userId = firstNonNull(state.userId, observation.get("userId"));
        state.sessionId = firstNonNull(state.sessionId, observation.get("sessionId"));
        state.tags = firstNonNull(state.tags, observation.get("tags"));
        state.environment = firstNonNull(state.environment, observation.get("environment"));
        var start = instant("startTime", observation.get("startTime"));
        if (start != null && (state.start == null || start.isBefore(state.start))) {
            state.start = start;
        }
        if (start != null && (state.latestStart == null || start.isAfter(state.latestStart))) {
            state.latestStart = start;
        }
        var end = instant("endTime", observation.get("endTime"));
        if (end != null && (state.end == null || end.isAfter(state.end))) {
            state.end = end;
        }
        if (observation.get("totalCost") instanceof Number cost) {
            state.cost += cost.doubleValue();
            state.hasCost = true;
        }
    }

    /** Traces newest first. */
    List<Trace> traces() {
        var result = new ArrayList<Trace>();
        traces.forEach((id, state) -> {
            var data = new LinkedHashMap<String, Object>();
            data.put("id", id);
            data.put("name", state.name != null ? state.name : state.rootName);
            data.put("timestamp", state.start != null ? state.start.toString() : null);
            data.put("userId", state.userId);
            data.put("sessionId", state.sessionId);
            data.put("tags", state.tags);
            data.put("environment", state.environment);
            if (state.start != null && state.end != null) {
                data.put("latency", (state.end.toEpochMilli() - state.start.toEpochMilli()) / 1000.0);
            }
            if (state.hasCost) {
                data.put("totalCost", state.cost);
            }
            data.put("observationCount", state.count);
            result.add(new Trace(id, state.start, state.latestStart, data));
        });
        result.sort(Comparator.comparing(Trace::timestamp, Comparator.nullsLast(Comparator.reverseOrder())));
        return result;
    }

    static Instant instant(String field, Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(String.valueOf(value));
        } catch (DateTimeParseException e) {
            throw new IllegalStateException("Langfuse returned an invalid observation " + field + " '" + value + "', expected an ISO-8601 instant.", e);
        }
    }

    /**
     * Scans observations until the cursor ends, {@code consumer} returns false or {@code cap} observations were read.
     * Returns true when more than {@code cap} observations exist, so the caller knows its view is incomplete.
     */
    static boolean scan(LangfuseClient client, Map<String, Object> query, int pageSize, int cap, String resource, Predicate<Map<String, Object>> consumer) {
        var seen = new long[1];
        client.walk("/v2/observations", query, pageSize, cap + 1L, resource, observation -> {
            if (++seen[0] > cap) {
                return false;
            }
            return consumer.test(observation);
        });
        return seen[0] > cap;
    }

    private static Object firstNonNull(Object current, Object candidate) {
        return current != null ? current : candidate;
    }

    /** Builds the observations `filter` parameter for the trace-level filters; trace name and tags are only filterable there. */
    static Map<String, Object> filters(RunContext runContext, Property<String> name, Property<String> userId, Property<String> sessionId, Property<List<String>> tags) throws Exception {
        var query = new LinkedHashMap<String, Object>();
        var conditions = new ArrayList<Map<String, Object>>();
        runContext.render(name).as(String.class).ifPresent(value ->
            conditions.add(Map.of("type", "string", "column", "traceName", "operator", "=", "value", value)));
        var rTags = runContext.render(tags).asList(String.class);
        if (!rTags.isEmpty()) {
            conditions.add(Map.of("type", "arrayOptions", "column", "tags", "operator", "all of", "value", rTags));
        }
        runContext.render(userId).as(String.class).ifPresent(value -> query.put("userId", value));
        runContext.render(sessionId).as(String.class).ifPresent(value -> query.put("sessionId", value));
        if (!conditions.isEmpty()) {
            try {
                query.put("filter", JacksonMapper.ofJson().writeValueAsString(conditions));
            } catch (Exception e) {
                throw new IllegalStateException("Failed to build the Langfuse trace filter: " + e.getMessage(), e);
            }
        }
        query.put("fields", FIELDS);
        return query;
    }
}
