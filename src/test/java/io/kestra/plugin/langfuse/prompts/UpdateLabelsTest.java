package io.kestra.plugin.langfuse.prompts;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.langfuse.LangfuseApiException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class UpdateLabelsTest {
    @Inject
    private RunContextFactory runContextFactory;

    private UpdateLabels.UpdateLabelsBuilder<?, ?> task(WireMockRuntimeInfo wm, List<String> labels) {
        return UpdateLabels.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .name(Property.ofValue("support-agent"))
            .promptVersion(Property.ofValue(3))
            .labels(Property.ofValue(labels));
    }

    private static void stubCurrent(String labels) {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent")).withQueryParam("version", equalTo("3"))
            .willReturn(okJson("{\"name\":\"support-agent\",\"version\":3,\"type\":\"text\",\"prompt\":\"x\",\"labels\":" + labels + ",\"config\":{}}")));
    }

    @Test
    void removesLabelsNotInTheList(WireMockRuntimeInfo wm) throws Exception {
        stubCurrent("[\"staging\",\"production\",\"latest\"]");
        stubFor(patch(urlPathEqualTo("/api/public/v2/prompts/support-agent/versions/3"))
            .withRequestBody(equalToJson("{\"newLabels\":[\"production\"],\"removeLabels\":[\"staging\"]}"))
            .willReturn(okJson("""
                {"name":"support-agent","version":3,"type":"text","prompt":"x","labels":["production"],"config":{}}
                """)));

        var output = task(wm, List.of("production")).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getLabels(), is(List.of("production")));
    }

    @Test
    void emptyListRemovesEveryLabel(WireMockRuntimeInfo wm) throws Exception {
        stubCurrent("[\"staging\",\"production\"]");
        stubFor(patch(urlPathEqualTo("/api/public/v2/prompts/support-agent/versions/3"))
            .withRequestBody(equalToJson("{\"newLabels\":[],\"removeLabels\":[\"staging\",\"production\"]}"))
            .willReturn(okJson("""
                {"name":"support-agent","version":3,"type":"text","prompt":"x","labels":[],"config":{}}
                """)));

        var output = task(wm, List.of()).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getLabels(), is(List.of()));
    }

    @Test
    void replacesLabels(WireMockRuntimeInfo wm) throws Exception {
        stubCurrent("[]");
        stubFor(patch(urlPathEqualTo("/api/public/v2/prompts/support-agent/versions/3"))
            .withRequestBody(equalToJson("{\"newLabels\":[\"production\"],\"removeLabels\":[]}"))
            .willReturn(okJson("""
                {"name":"support-agent","version":3,"type":"text","prompt":"x","labels":["production"],"config":{}}
                """)));

        var output = task(wm, List.of("production")).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getVersion(), is(3));
        assertThat(output.getLabels(), is(List.of("production")));
    }

    @Test
    void versionNotFound(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent")).willReturn(aResponse().withStatus(404)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm, List.of("production")).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("prompt 'support-agent' version 3"));
    }

    @Test
    void rejectsLatest(WireMockRuntimeInfo wm) {
        assertThrows(IllegalArgumentException.class, () -> task(wm, List.of("latest")).build().run(runContextFactory.of(Map.of())));
    }
}
