package io.kestra.plugin.langfuse.traces;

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

import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

@KestraTest
@WireMockTest
class TriggerTest {
    private static final String PATH = "/api/public/v2/observations";

    @Inject
    private RunContextFactory runContextFactory;

    private Trigger trigger(WireMockRuntimeInfo wm) {
        return Trigger.builder()
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .fromTimestamp(Property.ofValue(Instant.parse("2025-01-01T00:00:00Z")))
            .build();
    }

    private static String page(String... observations) {
        return "{\"data\":[" + String.join(",", observations) + "],\"meta\":{}}";
    }

    private static String trace(String id, String timestamp) {
        return "{\"id\":\"o-" + id + "\",\"traceId\":\"" + id + "\",\"startTime\":\"" + timestamp + "\",\"isRootObservation\":true,\"traceName\":\"chat\"}";
    }

    @Test
    void deliversNewTracesWithoutRefiring(WireMockRuntimeInfo wm) throws Exception {
        var t1 = trace("t1", "2025-01-01T10:00:00.000Z");
        var t2 = trace("t2", "2025-01-01T10:00:00.000Z");
        var t3 = trace("t3", "2025-01-01T11:00:00.000Z");

        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(t1, t2))).willSetStateTo("second"));
        // The inclusive fromStartTime returns the boundary traces again, in no guaranteed order
        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs("second")
            .willReturn(okJson(page(t3, t2, t1))).willSetStateTo("third"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs("third")
            .willReturn(okJson(page(t3))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        var first = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(first.isPresent(), is(true));
        assertThat(first.get().getTrigger().getVariables().get("size"), is(2L));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));

        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("an already delivered trace must not re-fire", third.isPresent(), is(false));

        verify(getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("fromStartTime", matching("2025-01-01T10:00:00Z")).withQueryParam("isRootObservation", equalTo("true")));
    }

    @Test
    void emptyFirstPollDoesNotFire(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page())));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }
}
