package io.kestra.plugin.langfuse.traces;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.langfuse.LangfuseApiException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class GetTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Get task(WireMockRuntimeInfo wm) {
        return Get.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .traceId(Property.ofValue("t1"))
            .build();
    }

    @Test
    void getTrace(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo("/api/public/traces/t1")).willReturn(okJson("""
            {"id":"t1","name":"chat","totalCost":0.002,"latency":1.5,"observations":[{"id":"o1"}],"scores":[]}
            """)));

        var output = task(wm).run(runContextFactory.of(Map.of()));

        assertThat(output.getTrace().get("id"), is("t1"));
        assertThat(output.getTrace().get("totalCost"), is(0.002));
        assertThat(output.getTrace().get("latency"), is(1.5));
    }

    @Test
    void notFound(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/traces/t1")).willReturn(aResponse().withStatus(404)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("trace 't1'"));
    }
}
