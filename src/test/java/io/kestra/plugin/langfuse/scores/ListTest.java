package io.kestra.plugin.langfuse.scores;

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
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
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

    @Test
    void listsAcrossCursorPages(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo("/api/public/v3/scores")).withQueryParam("cursor", absent()).withQueryParam("name", equalTo("quality"))
            .withQueryParam("fields", equalTo("details,subject")).willReturn(okJson("""
            {"data":[{"id":"s1","name":"quality","value":0.9,"subject":{"kind":"trace","id":"t1"}}],"meta":{"limit":1,"cursor":"c2"}}
            """)));
        stubFor(get(urlPathEqualTo("/api/public/v3/scores")).withQueryParam("cursor", equalTo("c2")).willReturn(okJson("""
            {"data":[{"id":"s2","name":"quality","value":0.5}],"meta":{"limit":1}}
            """)));

        var output = task(wm).name(Property.ofValue("quality")).pageSize(Property.ofValue(1)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getSize(), is(2L));
        assertThat(output.getRows(), hasSize(2));
        assertThat(output.getRows().getLast().get("id"), is("s2"));
    }

    @Test
    void observationIdRequiresTraceId(WireMockRuntimeInfo wm) {
        var task = task(wm).observationId(Property.ofValue("o1")).build();

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of(Map.of())));
    }

    @Test
    void notFound(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v3/scores")).willReturn(aResponse().withStatus(404)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getStatus(), is(404));
    }
}
