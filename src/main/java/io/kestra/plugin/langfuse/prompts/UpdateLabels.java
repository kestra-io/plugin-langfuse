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
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Update the labels of a Langfuse prompt version",
    description = """
        Replaces the labels of one prompt version with the given list: the current labels are read first and the ones not in the list are removed. \
        Langfuse moves a label that is already on another version of the same prompt to this one. The `latest` label is managed by Langfuse and cannot be set."""
)
@Plugin(
    examples = {
        @Example(
            title = "Promote a prompt version to production",
            full = true,
            code = """
                id: langfuse_promote_prompt
                namespace: company.team

                tasks:
                  - id: promote
                    type: io.kestra.plugin.langfuse.prompts.UpdateLabels
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-agent
                    promptVersion: 3
                    labels:
                      - production
                """
        )
    }
)
public class UpdateLabels extends AbstractLangfuseTask implements RunnableTask<PromptOutput> {
    @Schema(
        title = "Prompt name",
        description = """
            Name of the prompt. Folder-style names such as `team/support-agent` are supported."""
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Prompt version", description = "Version number whose labels are replaced.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<Integer> promptVersion;

    @Schema(title = "Labels", description = "New complete list of labels for this version. An empty list removes every label.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<List<String>> labels;

    @Override
    public PromptOutput run(RunContext runContext) throws Exception {
        var rName = runContext.render(name).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("name is required to update Langfuse prompt labels."));
        var rVersion = runContext.render(promptVersion).as(Integer.class)
            .orElseThrow(() -> new IllegalArgumentException("promptVersion is required to update Langfuse prompt labels."));
        var rLabels = runContext.render(labels).asList(String.class);
        if (rLabels.contains("latest")) {
            throw new IllegalArgumentException("The 'latest' label is managed by Langfuse and cannot be set on a prompt version.");
        }

        runContext.logger().info("Setting labels {} on Langfuse prompt '{}' version {}", rLabels, rName, rVersion);
        try (var client = LangfuseClient.create(runContext, this)) {
            var current = PromptOutput.fetch(client, rName, null, rVersion).getLabels();
            var removed = (current == null ? List.<String>of() : current).stream()
                .filter(label -> !rLabels.contains(label) && !"latest".equals(label))
                .toList();
            var body = client.patch(
                "/v2/prompts/" + LangfuseClient.encode(rName) + "/versions/" + rVersion,
                Map.of("newLabels", rLabels, "removeLabels", removed),
                "prompt '" + rName + "' version " + rVersion
            );
            return PromptOutput.from(body);
        }
    }
}
