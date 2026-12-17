package io.kestra.plugin.langfuse;

import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Holds the connection properties (duplicated from {@link AbstractLangfuseTask}, a trigger cannot extend
 * {@code Task}) and the KV persistence shared by the Langfuse pollers.
 */
@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractLangfuseTrigger extends AbstractTrigger implements PollingTriggerInterface, LangfuseConnectionInterface {
    @Schema(title = HOST_TITLE, description = HOST_DESCRIPTION)
    @Builder.Default
    @PluginProperty(group = "connection")
    protected Property<String> host = Property.ofValue(DEFAULT_HOST);

    @Schema(title = PUBLIC_KEY_TITLE, description = PUBLIC_KEY_DESCRIPTION)
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> publicKey;

    @Schema(title = SECRET_KEY_TITLE, description = SECRET_KEY_DESCRIPTION)
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> secretKey;

    @Schema(
        title = "Polling interval",
        description = "How often to poll Langfuse. Defaults to `PT1M` (every minute)."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    protected Duration interval = Duration.ofMinutes(1);

    /** Length-prefixes each segment so ("ab", "c") and ("a", "bc") never share a key. */
    protected String stateKey(String kind, String flowId) {
        return "langfuse_" + kind + "_" + flowId.length() + "_" + flowId + "_" + getId().length() + "_" + getId();
    }

    /** A read failure must not look like "no state yet": that would silently reset the trigger to its first poll. */
    protected Optional<String> readState(RunContext runContext, String namespace, String key) {
        try {
            return runContext.namespaceKv(namespace).getValue(key).map(value -> String.valueOf(value.value()));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read Langfuse trigger state '" + key + "' from the namespace KV store; refusing to treat it as a first poll: " + e.getMessage(), e);
        }
    }

    protected void writeState(RunContext runContext, String namespace, String key, String value) {
        try {
            runContext.namespaceKv(namespace).put(key, new KVValueAndMetadata(new KVMetadata(null, (Instant) null), value));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist Langfuse trigger state '" + key + "' in the namespace KV store; the next poll could re-deliver the same items: " + e.getMessage(), e);
        }
    }
}
