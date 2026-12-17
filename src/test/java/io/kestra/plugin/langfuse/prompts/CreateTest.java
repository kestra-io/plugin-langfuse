package io.kestra.plugin.langfuse.prompts;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class CreateTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Create.CreateBuilder<?, ?> task(WireMockRuntimeInfo wm) {
        return Create.builder()
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .name(Property.ofValue("support-agent"));
    }

    @Test
    void textPrompt(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlPathEqualTo("/api/public/v2/prompts")).willReturn(okJson("""
            {"name":"support-agent","version":5,"type":"text","prompt":"Be helpful","labels":["production"],"config":{"temperature":0.2}}
            """)));

        var output = task(wm)
            .text(Property.ofValue("Be helpful"))
            .labels(Property.ofValue(List.of("production")))
            .config(Property.ofValue(Map.of("temperature", 0.2)))
            .build()
            .run(runContextFactory.of(Map.of()));

        assertThat(output.getVersion(), is(5));
        assertThat(output.getLabels(), is(List.of("production")));
        verify(postRequestedFor(urlPathEqualTo("/api/public/v2/prompts")).withRequestBody(equalToJson("""
            {"name":"support-agent","type":"text","prompt":"Be helpful","labels":["production"],"tags":[],"config":{"temperature":0.2}}
            """)));
    }

    @Test
    void chatPrompt(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlPathEqualTo("/api/public/v2/prompts")).willReturn(okJson("""
            {"name":"support-agent","version":1,"type":"chat","prompt":[{"role":"system","content":"Hi"}],"labels":[],"config":{}}
            """)));

        var output = task(wm)
            .promptType(Property.ofValue(Create.PromptType.CHAT))
            .messages(Property.ofValue(List.of(Map.of("role", "system", "content", "Hi"))))
            .commitMessage(Property.ofValue("init"))
            .build()
            .run(runContextFactory.of(Map.of()));

        assertThat(output.getType(), is("chat"));
        verify(postRequestedFor(urlPathEqualTo("/api/public/v2/prompts")).withRequestBody(equalToJson("""
            {"name":"support-agent","type":"chat","prompt":[{"role":"system","content":"Hi","type":"chatmessage"}],"labels":[],"tags":[],"commitMessage":"init"}
            """)));
    }

    @Test
    void rejectsLatestLabel(WireMockRuntimeInfo wm) {
        var task = task(wm).text(Property.ofValue("x")).labels(Property.ofValue(List.of("latest"))).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("latest"));
    }

    @Test
    void requiresTextForTextPrompt(WireMockRuntimeInfo wm) {
        var task = task(wm).build();

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of(Map.of())));
    }
}
