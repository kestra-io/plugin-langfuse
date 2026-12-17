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

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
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
        stubFor(get(urlPathEqualTo("/api/public/v2/observations")).withQueryParam("traceId", equalTo("t1")).willReturn(okJson("""
            {"data":[
              {"id":"o1","traceId":"t1","startTime":"2025-01-01T10:00:00Z","endTime":"2025-01-01T10:00:02Z","name":"root","isRootObservation":true,"totalCost":0.002,"traceName":"chat","userId":"u1"},
              {"id":"o2","traceId":"t1","startTime":"2025-01-01T10:00:00Z","endTime":"2025-01-01T10:00:01Z","name":"llm","totalCost":0.001}
            ],"meta":{}}
            """)));

        var output = task(wm).run(runContextFactory.of(Map.of()));

        assertThat(output.getTrace().get("id"), is("t1"));
        assertThat(output.getTrace().get("name"), is("chat"));
        assertThat(output.getTrace().get("totalCost"), is(0.003));
        assertThat(output.getTrace().get("latency"), is(2.0));
        assertThat((java.util.List<?>) output.getTrace().get("observations"), hasSize(2));
    }

    @Test
    void traceWithoutObservationsIsNotFound(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/observations")).willReturn(okJson("{\"data\":[],\"meta\":{}}")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).run(runContextFactory.of(Map.of())));
        assertThat(e.getStatus(), is(404));
        assertThat(e.getMessage(), containsString("trace 't1'"));
    }

    @Test
    void notFound(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/observations")).willReturn(aResponse().withStatus(404)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("trace 't1'"));
    }

    @Test
    void notFoundCarriesTheLangfuseMessage(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/observations")).willReturn(aResponse().withStatus(404).withBody("{\"message\":\"v2 observations API is not enabled\"}")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("v2 observations API is not enabled"));
    }

    @Test
    void tracesAboveTheObservationCapAreTruncated(WireMockRuntimeInfo wm) throws Exception {
        for (var page = 0; page < 11; page++) {
            var data = new StringBuilder();
            for (var i = 0; i < 1000; i++) {
                data.append(i > 0 ? "," : "").append("{\"id\":\"o").append(page * 1000 + i).append("\",\"traceId\":\"t1\",\"startTime\":\"2025-01-01T10:00:00Z\"}");
            }
            var stub = get(urlPathEqualTo("/api/public/v2/observations"));
            stub = page == 0 ? stub.withQueryParam("cursor", absent()) : stub.withQueryParam("cursor", equalTo("c" + page));
            stubFor(stub.willReturn(okJson("{\"data\":[" + data + "],\"meta\":{" + (page < 10 ? "\"cursor\":\"c" + (page + 1) + "\"" : "") + "}}")));
        }

        var output = task(wm).run(runContextFactory.of(Map.of()));

        assertThat(output.getTrace().get("observationCount"), is(10000));
        assertThat((java.util.List<?>) output.getTrace().get("observations"), hasSize(10000));
    }
}
