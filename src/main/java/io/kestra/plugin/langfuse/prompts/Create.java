package io.kestra.plugin.langfuse.prompts;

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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a Langfuse prompt version",
    description = """
        Creates a new version of a prompt (the prompt is created if it does not exist yet). \
        Set `promptType` to `TEXT` and fill `text`, or set it to `CHAT` and fill `messages`. \
        Langfuse moves any label given in `labels` from the previous version to the new one."""
)
@Plugin(
    examples = {
        @Example(
            title = "Create a text prompt and label it production",
            full = true,
            code = """
                id: langfuse_create_prompt
                namespace: company.team

                tasks:
                  - id: create_prompt
                    type: io.kestra.plugin.langfuse.prompts.Create
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-agent
                    promptType: TEXT
                    text: "You are a helpful support agent for {{ '{{company}}' }}."
                    labels:
                      - production
                    config:
                      temperature: 0.2
                """
        ),
        @Example(
            title = "Create a chat prompt",
            full = true,
            code = """
                id: langfuse_create_chat_prompt
                namespace: company.team

                tasks:
                  - id: create_prompt
                    type: io.kestra.plugin.langfuse.prompts.Create
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-chat
                    promptType: CHAT
                    messages:
                      - role: system
                        content: You are a helpful support agent.
                      - role: user
                        content: "{{ '{{question}}' }}"
                    commitMessage: Initial chat prompt
                """
        )
    }
)
public class Create extends AbstractLangfuseTask implements RunnableTask<PromptOutput> {
    public enum PromptType {
        TEXT,
        CHAT
    }

    @Schema(
        title = "Prompt name",
        description = """
            Name of the prompt. Folder-style names such as `team/support-agent` are supported."""
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Prompt type", description = "`TEXT` uses `text`, `CHAT` uses `messages`. Defaults to `TEXT`.")
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<PromptType> promptType = Property.ofValue(PromptType.TEXT);

    @Schema(
        title = "Text",
        description = """
            Prompt content for a `TEXT` prompt. Use `{{variable}}` for Langfuse variables, escaped in Kestra as `{{ '{{variable}}' }}`."""
    )
    @PluginProperty(group = "main")
    private Property<String> text;

    @Schema(
        title = "Messages",
        description = """
            Messages of a `CHAT` prompt, each with a `role` and a `content`. A message without `type` is sent as a `chatmessage`."""
    )
    @PluginProperty(group = "main")
    private Property<List<Map<String, Object>>> messages;

    @Schema(
        title = "Labels",
        description = """
            Labels to attach to the new version, for example `production`. `latest` is managed by Langfuse and cannot be set."""
    )
    @PluginProperty(group = "processing")
    private Property<List<String>> labels;

    @Schema(title = "Tags", description = "Tags to attach to the prompt.")
    @PluginProperty(group = "processing")
    private Property<List<String>> tags;

    @Schema(title = "Config", description = "Arbitrary JSON config stored with the prompt, such as model parameters.")
    @PluginProperty(group = "advanced")
    private Property<Map<String, Object>> config;

    @Schema(title = "Commit message", description = "Optional message describing this version.")
    @PluginProperty(group = "advanced")
    private Property<String> commitMessage;

    @Override
    public PromptOutput run(RunContext runContext) throws Exception {
        var rName = runContext.render(name).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("name is required to create a Langfuse prompt."));
        var rType = runContext.render(promptType).as(PromptType.class).orElse(PromptType.TEXT);

        var body = new LinkedHashMap<String, Object>();
        body.put("name", rName);
        switch (rType) {
            case TEXT -> {
                var rText = runContext.render(text).as(String.class)
                    .orElseThrow(() -> new IllegalArgumentException("'text' is required when promptType is TEXT."));
                body.put("type", "text");
                body.put("prompt", rText);
            }
            case CHAT -> {
                var rMessages = runContext.render(messages).asList(Map.class);
                if (rMessages.isEmpty()) {
                    throw new IllegalArgumentException("'messages' is required when promptType is CHAT.");
                }
                var chatMessages = new ArrayList<Map<String, Object>>();
                for (var message : rMessages) {
                    var copy = new LinkedHashMap<String, Object>();
                    message.forEach((key, value) -> copy.put(String.valueOf(key), value));
                    copy.putIfAbsent("type", "chatmessage");
                    chatMessages.add(copy);
                }
                body.put("type", "chat");
                body.put("prompt", chatMessages);
            }
        }

        var rLabels = runContext.render(labels).asList(String.class);
        if (rLabels.contains("latest")) {
            throw new IllegalArgumentException("The 'latest' label is managed by Langfuse and cannot be set on a prompt.");
        }
        body.put("labels", rLabels);
        body.put("tags", runContext.render(tags).asList(String.class));
        var rConfig = runContext.render(config).asMap(String.class, Object.class);
        if (!rConfig.isEmpty()) {
            body.put("config", rConfig);
        }
        runContext.render(commitMessage).as(String.class).ifPresent(value -> body.put("commitMessage", value));

        runContext.logger().info("Creating Langfuse prompt '{}' ({})", rName, rType);
        try (var client = LangfuseClient.create(runContext, this)) {
            return PromptOutput.from(client.post("/v2/prompts", body, "prompt '" + rName + "'"));
        }
    }
}
