package io.kestra.plugin.langfuse.traces;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.langfuse.LangfuseApiException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class ListTest {
    private static final String PATH = "/api/public/v2/observations";

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private ModelValidator modelValidator;

    private List.ListBuilder<?, ?> task(WireMockRuntimeInfo wm) {
        return List.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"));
    }

    private static String observation(String id, String traceId, String start, String end, double cost, boolean root) {
        return """
            {"id":"%s","traceId":"%s","startTime":"%s","endTime":"%s","name":"obs-%s","isRootObservation":%s,"userId":"u1","sessionId":"s1",
             "totalCost":%s,"traceName":"chat","tags":["prod"],"environment":"default"}
            """.formatted(id, traceId, start, end, id, root, cost);
    }

    /** Root observations come on two cursor pages, newest first; each trace is then loaded by its own query. */
    private void stubTwoPages() {
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("isRootObservation", equalTo("true")).withQueryParam("cursor", absent()).willReturn(okJson("""
            {"data":[%s],"meta":{"cursor":"c2"}}
            """.formatted(observation("o1", "t1", "2025-01-01T10:00:00Z", "2025-01-01T10:00:04Z", 0.001, true)))));
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("isRootObservation", equalTo("true")).withQueryParam("cursor", equalTo("c2")).willReturn(okJson("""
            {"data":[%s],"meta":{}}
            """.formatted(observation("o4", "t2", "2025-01-01T09:00:00Z", "2025-01-01T09:00:10Z", 0.5, true)))));
        var o1 = observation("o1", "t1", "2025-01-01T10:00:00Z", "2025-01-01T10:00:04Z", 0.001, true);
        var o2 = observation("o2", "t1", "2025-01-01T10:00:01Z", "2025-01-01T10:00:02Z", 0.002, false);
        var o3 = observation("o3", "t1", "2025-01-01T10:00:02Z", "2025-01-01T10:00:03Z", 0.003, false);
        var o4 = observation("o4", "t2", "2025-01-01T09:00:00Z", "2025-01-01T09:00:10Z", 0.5, true);
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("filter", containing("[\"t1\",\"t2\"]")).willReturn(okJson("""
            {"data":[%s,%s,%s,%s],"meta":{}}
            """.formatted(o1, o2, o3, o4))));
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("filter", containing("[\"t1\"]")).willReturn(okJson("""
            {"data":[%s,%s,%s],"meta":{}}
            """.formatted(o1, o2, o3))));
    }

    @Test
    void loadsTracesInBatchesOfOneHundredIds(WireMockRuntimeInfo wm) throws Exception {
        var roots = new StringBuilder();
        for (var i = 0; i < 250; i++) {
            roots.append(i > 0 ? "," : "").append(observation("o" + i, "t" + i, "2025-01-01T10:00:00Z", "2025-01-01T10:00:04Z", 0.001, true));
        }
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("isRootObservation", equalTo("true")).willReturn(okJson("{\"data\":[" + roots + "],\"meta\":{}}")));
        stubFor(get(urlPathEqualTo(PATH)).withQueryParam("filter", containing("any of")).willReturn(okJson("{\"data\":[],\"meta\":{}}")));

        task(wm).build().run(runContextFactory.of(Map.of()));

        verify(3, getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("filter", containing("any of")));
    }

    @Test
    void groupsObservationsByTraceAcrossCursorPages(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm)
            .name(Property.ofValue("chat"))
            .tags(Property.ofValue(java.util.List.of("prod")))
            .userId(Property.ofValue("u1"))
            .fromTimestamp(Property.ofValue(Instant.parse("2025-01-01T00:00:00Z")))
            .build()
            .run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(2L));
        var newest = output.getRows().getFirst();
        assertThat(newest.get("id"), is("t1"));
        assertThat(newest.get("name"), is("chat"));
        assertThat(newest.get("totalCost"), is(0.006));
        assertThat(newest.get("latency"), is(4.0));
        assertThat(newest.get("observationCount"), is(3));
        assertThat(newest.get("userId"), is("u1"));
        assertThat(output.getRows().get(1).get("id"), is("t2"));

        verify(getRequestedFor(urlPathEqualTo(PATH))
            .withQueryParam("isRootObservation", equalTo("true"))
            .withQueryParam("fromStartTime", equalTo("2025-01-01T00:00:00Z"))
            .withQueryParam("userId", equalTo("u1"))
            .withQueryParam("filter", containing("traceName"))
            .withQueryParam("filter", containing("all of")));
    }

    @Test
    void maxResultsCapsTraces(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).maxResults(Property.ofValue(1)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getRows(), hasSize(1));
        var trace = output.getRows().getFirst();
        assertThat(trace.get("id"), is("t1"));
        assertThat("a picked trace keeps all its observations", trace.get("observationCount"), is(3));
        assertThat(trace.get("totalCost"), is(0.006));
        verify(0, getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("filter", containing("\"t2\"")));
    }

    @Test
    void defaultsToOneThousandObservationsPerPage(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        task(wm).build().run(runContextFactory.of(Map.of()));

        verify(getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("isRootObservation", equalTo("true")).withQueryParam("limit", equalTo("1000")));
    }

    @Test
    void maxObservationsCapsTheScan(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).maxObservations(Property.ofValue(2)).pageSize(Property.ofValue(2)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getRows(), hasSize(1));
        assertThat(output.getRows().getFirst().get("observationCount"), is(2));
    }

    @Test
    void fetchOne(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).fetchType(Property.ofValue(FetchType.FETCH_ONE)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(1L));
        assertThat(output.getRow().get("id"), is("t1"));
        assertThat(output.getRow().get("observationCount"), is(3));
        assertThat(output.getRows(), nullValue());
    }

    @Test
    void store(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).fetchType(Property.ofValue(FetchType.STORE)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(2L));
        assertThat(output.getUri(), is(notNullValue()));
    }

    @Test
    void unauthorized(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(401)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("publicKey and secretKey"));
    }

    @Test
    void rateLimitSurfacesRetryAfter(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "7")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("Retry-After: 7"));
    }

    @Test
    void removedEndpointIsReported(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(410)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getStatus(), is(410));
    }

    @Test
    void errorMessagesNeverCarryCredentialsOrRawBodies(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(400)
            .withBody("{\"message\":\"bad key sk-lf-secret123 for pk-lf-pub456 Basic dGVzdDp0ZXN0\"}")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("bad key"));
        assertThat(e.getMessage().contains("sk-lf-secret123"), is(false));
        assertThat(e.getMessage().contains("pk-lf-pub456"), is(false));
        assertThat(e.getMessage().contains("dGVzdDp0ZXN0"), is(false));
    }

    @Test
    void nonJsonErrorBodyIsDropped(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(502).withBody("<html>token=abc</html>")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("HTTP 502"));
        assertThat(e.getMessage().contains("token=abc"), is(false));
    }

    @Test
    void limitsAreBounded(WireMockRuntimeInfo wm) {
        var valid = task(wm).id("list").type(List.class.getName());
        assertThat(modelValidator.isValid(valid.build()).isPresent(), is(false));
        assertThat(modelValidator.isValid(task(wm).id("list").type(List.class.getName()).maxResults(Property.ofValue(10001)).build()).isPresent(), is(true));
        assertThat(modelValidator.isValid(task(wm).id("list").type(List.class.getName()).maxObservations(Property.ofValue(100001)).build()).isPresent(), is(true));
    }
}
