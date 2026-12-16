package io.kestra.plugin.langfuse.prompts;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.langfuse.TriggerTestContexts;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

@KestraTest
@WireMockTest
class TriggerTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static String prompt(int version) {
        return """
            {"name":"support-agent","version":%d,"type":"text","prompt":"x","labels":["production"],"config":{}}
            """.formatted(version);
    }

    private Trigger trigger(WireMockRuntimeInfo wm) {
        return Trigger.builder()
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .name(Property.ofValue("support-agent"))
            .build();
    }

    @Test
    void firstPollRecordsOnlyThenFiresOnceOnVersionChange(WireMockRuntimeInfo wm) throws Exception {
        var path = urlPathEqualTo("/api/public/v2/prompts/support-agent");
        stubFor(get(path).inScenario("versions").whenScenarioStateIs(Scenario.STARTED).willReturn(okJson(prompt(1))).willSetStateTo("second"));
        stubFor(get(path).inScenario("versions").whenScenarioStateIs("second").willReturn(okJson(prompt(2))).willSetStateTo("third"));
        stubFor(get(path).inScenario("versions").whenScenarioStateIs("third").willReturn(okJson(prompt(2))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat("first poll must not fire", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(second.isPresent(), is(true));
        var variables = second.get().getTrigger().getVariables();
        assertThat(variables.get("name"), is("support-agent"));
        assertThat(variables.get("label"), is("production"));
        assertThat(variables.get("version"), is(2));
        assertThat(variables.get("previousVersion"), is(1));

        assertThat("same version must not re-fire", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }
}
