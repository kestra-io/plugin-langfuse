package io.kestra.plugin.langfuse;

import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;

import java.time.ZonedDateTime;
import java.util.AbstractMap;
import java.util.Map;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;

/**
 * Builds the trigger test context from stable core APIs: {@code TestsUtils.mockTrigger} returns a different
 * state type on Kestra 2.2 than on 1.3/2.0, so the test sources would not compile on both.
 */
public final class TriggerTestContexts {
    private TriggerTestContexts() {
    }

    public static Map.Entry<ConditionContext, TriggerContext> of(RunContextFactory runContextFactory, AbstractTrigger trigger) {
        var flow = Flow.builder()
            .namespace("io.kestra.plugin.langfuse.test")
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .revision(1)
            .build();

        var triggerContext = TriggerContext.builder()
            .triggerId(trigger.getId())
            .flowId(flow.getId())
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .date(ZonedDateTime.now())
            .build();

        var runContext = runContextFactory.initializer()
            .forScheduler((DefaultRunContext) runContextFactory.of(flow, trigger), triggerContext, trigger);

        return new AbstractMap.SimpleEntry<>(
            ConditionContext.builder().runContext(runContext).flow(flow).build(),
            triggerContext
        );
    }
}
