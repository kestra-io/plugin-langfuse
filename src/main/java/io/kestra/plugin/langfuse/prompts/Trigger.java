package io.kestra.plugin.langfuse.prompts;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerOutput;
import io.kestra.core.models.triggers.TriggerService;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.langfuse.AbstractLangfuseTrigger;
import io.kestra.plugin.langfuse.LangfuseClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.Optional;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Trigger a flow when a Langfuse prompt version changes",
    description = """
        Polls the version served for a prompt name and label, and starts an execution when it differs from the \
        last version seen. The last version is stored in the namespace KV store, per flow and trigger. \
        The first poll only records the current version and does not start an execution. \
        The state is written before the execution is returned: if the KV write fails, the poll fails and emits no execution, and the next poll retries it."""
)
@Plugin(
    examples = {
        @Example(
            title = "Run a flow when the production prompt changes",
            full = true,
            code = """
                id: langfuse_prompt_changed
                namespace: company.team

                tasks:
                  - id: log_change
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ trigger.name }} moved from version {{ trigger.previousVersion }} to {{ trigger.version }}"

                triggers:
                  - id: prompt_watcher
                    type: io.kestra.plugin.langfuse.prompts.Trigger
                    publicKey: "{{ secret('LANGFUSE_PUBLIC_KEY') }}"
                    secretKey: "{{ secret('LANGFUSE_SECRET_KEY') }}"
                    name: support-agent
                    label: production
                    interval: PT5M
                """
        )
    }
)
public class Trigger extends AbstractLangfuseTrigger implements TriggerOutput<Trigger.Output> {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();

    @Schema(title = "Prompt name", description = "Name of the prompt to watch.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Label", description = "Label to watch. Defaults to `production`.")
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<String> label = Property.ofValue("production");

    @Override
    public Optional<Execution> evaluate(ConditionContext conditionContext, TriggerContext context) throws Exception {
        var runContext = conditionContext.getRunContext();
        var rName = runContext.render(name).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("name is required to watch a Langfuse prompt."));
        var rLabel = runContext.render(label).as(String.class).orElse("production");

        var key = stateKey("prompt", context.getFlowId());
        var previous = readState(runContext, context.getNamespace(), key).map(this::parseState).orElse(null);

        PromptOutput prompt;
        try (var client = LangfuseClient.create(runContext, this)) {
            prompt = PromptOutput.fetch(client, rName, rLabel, null);
        }

        var sameTarget = previous != null && rName.equals(previous.getName()) && rLabel.equals(previous.getLabel());
        if (sameTarget && prompt.getVersion().equals(previous.getVersion())) {
            return Optional.empty();
        }

        writeState(runContext, context.getNamespace(), key, MAPPER.writeValueAsString(new State(rName, rLabel, prompt.getVersion())));

        if (!sameTarget) {
            runContext.logger().info("First poll: recorded version {} of Langfuse prompt '{}' with label '{}'", prompt.getVersion(), rName, rLabel);
            return Optional.empty();
        }

        runContext.logger().info("Langfuse prompt '{}' with label '{}' moved from version {} to {}", rName, rLabel, previous.getVersion(), prompt.getVersion());
        var output = Output.builder()
            .name(rName)
            .label(rLabel)
            .version(prompt.getVersion())
            .previousVersion(previous.getVersion())
            .build();
        return Optional.of(TriggerService.generateExecution(this, conditionContext, context, output));
    }

    private State parseState(String raw) {
        try {
            return MAPPER.readValue(raw, State.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unparseable Langfuse prompt trigger state '" + raw + "'; refusing to treat it as a first poll: " + e.getMessage(), e);
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    private static class State {
        private String name;
        private String label;
        private Integer version;
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Prompt name")
        private final String name;

        @Schema(title = "Label watched")
        private final String label;

        @Schema(title = "New version", description = "Version now served for the label.")
        private final Integer version;

        @Schema(title = "Previous version", description = "Version served for the label at the previous poll.")
        private final Integer previousVersion;
    }
}
