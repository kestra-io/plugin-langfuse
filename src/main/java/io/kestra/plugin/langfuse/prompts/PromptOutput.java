package io.kestra.plugin.langfuse.prompts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Builder
@Getter
public class PromptOutput implements Output {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();

    @Schema(title = "Prompt name")
    private final String name;

    @Schema(title = "Prompt version", description = "Version number of the prompt, incremented on each creation.")
    private final Integer version;

    @Schema(title = "Labels", description = "Labels currently attached to this version, for example `production`.")
    private final List<String> labels;

    @Schema(title = "Prompt type", description = "`text` or `chat`.")
    private final String type;

    @Schema(
        title = "Prompt content",
        description = """
            A string for a `text` prompt, or a list of messages (`role`, `content`) for a `chat` prompt."""
    )
    private final Object prompt;

    @Schema(title = "Prompt config", description = "Arbitrary JSON config stored with the prompt, such as model parameters.")
    private final Map<String, Object> config;

    public static PromptOutput from(JsonNode node) {
        return PromptOutput.builder()
            .name(node.path("name").asText(null))
            .version(node.hasNonNull("version") ? node.get("version").asInt() : null)
            .labels(MAPPER.convertValue(node.path("labels"), new TypeReference<List<String>>() {}))
            .type(node.path("type").asText(null))
            .prompt(node.hasNonNull("prompt") ? MAPPER.convertValue(node.get("prompt"), Object.class) : null)
            .config(node.path("config").isObject() ? MAPPER.convertValue(node.get("config"), new TypeReference<Map<String, Object>>() {}) : null)
            .build();
    }

    /** Fetches a prompt; with neither label nor version Langfuse serves the `production` label. */
    public static PromptOutput fetch(LangfuseClient client, String name, String label, Integer version) {
        var query = new LinkedHashMap<String, Object>();
        if (label != null) {
            query.put("label", label);
        }
        if (version != null) {
            query.put("version", version);
        }
        var target = label != null ? " with label '" + label + "'" : version != null ? " version " + version : " with label 'production'";
        var body = client.get("/v2/prompts/" + LangfuseClient.encode(name), query, "prompt '" + name + "'" + target);
        return from(body);
    }
}
