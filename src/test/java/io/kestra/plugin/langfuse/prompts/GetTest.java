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
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class GetTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Get.GetBuilder<?, ?> task(WireMockRuntimeInfo wm) {
        return Get.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl() + "/"))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .name(Property.ofValue("support-agent"));
    }

    @Test
    void textPrompt(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent"))
            .withBasicAuth("pk", "sk")
            .withQueryParam("label", equalTo("production"))
            .willReturn(okJson("""
                {"name":"support-agent","version":4,"type":"text","prompt":"Be helpful","labels":["production","latest"],"config":{"temperature":0.2}}
                """)));

        var output = task(wm).label(Property.ofValue("production")).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getName(), is("support-agent"));
        assertThat(output.getVersion(), is(4));
        assertThat(output.getType(), is("text"));
        assertThat(output.getPrompt(), is("Be helpful"));
        assertThat(output.getLabels(), is(List.of("production", "latest")));
        assertThat(output.getConfig().get("temperature"), is(0.2));
    }

    @Test
    void chatPromptByVersionEncodesName(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/team%2Fchat"))
            .withQueryParam("version", equalTo("2"))
            .willReturn(okJson("""
                {"name":"team/chat","version":2,"type":"chat","prompt":[{"role":"system","content":"Hi","type":"chatmessage"}],"labels":[],"config":{}}
                """)));

        var output = task(wm).name(Property.ofValue("team/chat")).promptVersion(Property.ofValue(2)).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getType(), is("chat"));
        assertThat(output.getPrompt(), instanceOf(List.class));
        assertThat(((Map<?, ?>) ((List<?>) output.getPrompt()).getFirst()).get("role"), is("system"));
    }

    @Test
    void defaultsToProductionWhenNoLabelNorVersion(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent")).willReturn(okJson("""
            {"name":"support-agent","version":1,"type":"text","prompt":"x","labels":["production"],"config":{}}
            """)));

        task(wm).build().run(runContextFactory.of(Map.of()));

        verify(getRequestedFor(urlPathEqualTo("/api/public/v2/prompts/support-agent")));
    }

    @Test
    void rejectsLabelAndVersion(WireMockRuntimeInfo wm) {
        var task = task(wm).label(Property.ofValue("production")).promptVersion(Property.ofValue(1)).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("not both"));
    }

    @Test
    void notFoundNamesPromptAndLabel(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent")).willReturn(aResponse().withStatus(404).withBody("{\"message\":\"not found\"}")));

        var task = task(wm).label(Property.ofValue("staging")).build();

        var e = assertThrows(LangfuseApiException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getStatus(), is(404));
        assertThat(e.getMessage(), containsString("prompt 'support-agent' with label 'staging'"));
    }

    @Test
    void unauthorizedMentionsKeysAndRegion(WireMockRuntimeInfo wm) {
        stubFor(get(urlPathEqualTo("/api/public/v2/prompts/support-agent")).willReturn(aResponse().withStatus(401)));

        var e = assertThrows(LangfuseApiException.class, () -> task(wm).build().run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("publicKey and secretKey"));
        assertThat(e.getMessage(), containsString("region"));
        assertThat(e.getMessage().contains("sk"), is(false));
    }
}
