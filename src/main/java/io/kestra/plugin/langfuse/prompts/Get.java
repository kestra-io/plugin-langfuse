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

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a Langfuse prompt",
    description = """
        Fetches a prompt by name, by label or by version. Set `label` or `promptVersion`, not both. \
        With neither, Langfuse returns the version labeled `production`."""
)
@Plugin(
    examples = {
        @Example(
            title = "Fetch the production version of a prompt",
            full = true,
            code = """
                id: langfuse_get_prompt
                namespace: company.team

                tasks:
                  - id: get_prompt
                    type: io.kestra.plugin.langfuse.prompts.Get
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-agent
                    label: production

                  - id: log_prompt
                    type: io.kestra.plugin.core.log.Log
                    message: "Prompt version {{ outputs.get_prompt.version }}: {{ outputs.get_prompt.prompt }}"
                """
        )
    }
)
public class Get extends AbstractLangfuseTask implements RunnableTask<PromptOutput> {
    @Schema(
        title = "Prompt name",
        description = """
            Name of the prompt. Folder-style names such as `team/support-agent` are supported."""
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(
        title = "Label",
        description = """
            Fetch the version carrying this label, for example `production` or `latest`. Cannot be combined with `promptVersion`."""
    )
    @PluginProperty(group = "main")
    private Property<String> label;

    @Schema(title = "Prompt version", description = "Fetch this exact version number. Cannot be combined with `label`.")
    @PluginProperty(group = "main")
    private Property<Integer> promptVersion;

    @Override
    public PromptOutput run(RunContext runContext) throws Exception {
        var rName = runContext.render(name).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("name is required to fetch a Langfuse prompt."));
        var rLabel = runContext.render(label).as(String.class).orElse(null);
        var rVersion = runContext.render(promptVersion).as(Integer.class).orElse(null);
        if (rLabel != null && rVersion != null) {
            throw new IllegalArgumentException("Set either 'label' or 'promptVersion' to fetch Langfuse prompt '" + rName + "', not both.");
        }

        runContext.logger().info("Fetching Langfuse prompt '{}'", rName);
        try (var client = LangfuseClient.create(runContext, this)) {
            return PromptOutput.fetch(client, rName, rLabel, rVersion);
        }
    }
}
