package io.kestra.plugin.langfuse;

import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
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
public abstract class AbstractLangfuseTask extends Task implements LangfuseConnectionInterface {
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
}
