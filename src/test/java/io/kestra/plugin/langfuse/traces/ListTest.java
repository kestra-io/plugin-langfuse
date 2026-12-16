package io.kestra.plugin.langfuse.traces;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.langfuse.LangfuseApiException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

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
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class ListTest {
    @Inject
    private RunContextFactory runContextFactory;

    private List.ListBuilder<?, ?> task(WireMockRuntimeInfo wm) {
        return List.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"));
    }

    private void stubTwoPages() {
        stubFor(get(urlPathEqualTo("/api/public/traces")).withQueryParam("page", equalTo("1")).willReturn(okJson("""
            {"data":[{"id":"t1","name":"chat"},{"id":"t2","name":"chat"}],"meta":{"page":1,"limit":2,"totalItems":3,"totalPages":2}}
            """)));
        stubFor(get(urlPathEqualTo("/api/public/traces")).withQueryParam("page", equalTo("2")).willReturn(okJson("""
            {"data":[{"id":"t3","name":"chat"}],"meta":{"page":2,"limit":2,"totalItems":3,"totalPages":2}}
            """)));
    }

    @Test
    void fetchPagesThroughAllResults(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm)
            .pageSize(Property.ofValue(2))
            .name(Property.ofValue("chat"))
            .fromTimestamp(Property.ofValue(Instant.parse("2025-01-01T00:00:00Z")))
            .build()
            .run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(3L));
        assertThat(output.getRows(), hasSize(3));
        assertThat(output.getRows().get(2).get("id"), is("t3"));
    }

    @Test
    void maxResultsCapsPaging(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).pageSize(Property.ofValue(2)).maxResults(Property.ofValue(2)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getRows(), hasSize(2));
    }

    @Test
    void fetchOne(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).fetchType(Property.ofValue(FetchType.FETCH_ONE)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(1L));
        assertThat(output.getRow().get("id"), is("t1"));
        assertThat(output.getRows(), nullValue());
    }

    @Test
    void store(WireMockRuntimeInfo wm) throws Exception {
        stubTwoPages();

        var output = task(wm).pageSize(Property.ofValue(2)).fetchType(Property.ofValue(FetchType.STORE)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(3L));
        assertThat(output.getUri(), is(notNullValue()));
    }

    @Test
    void unauthorized(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/traces")).willReturn(aResponse().withStatus(401)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("publicKey and secretKey"));
    }

    @Test
    void rateLimitSurfacesRetryAfter(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/traces")).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "7")));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("Retry-After: 7"));
    }
}
