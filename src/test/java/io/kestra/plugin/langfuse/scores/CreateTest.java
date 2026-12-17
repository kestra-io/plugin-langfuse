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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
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
            .traceId(Property.ofValue("t1"))
            .name(Property.ofValue("quality"));
    }

    @Test
    void numericScore(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlPathEqualTo("/api/public/scores")).withBasicAuth("pk", "sk").willReturn(aResponse().withStatus(202).withBody("{\"message\":\"Accepted\"}")));

        var output = task(wm).scoreId(Property.ofValue("s-1")).value(Property.ofValue("0.9")).observationId(Property.ofValue("o1")).comment(Property.ofValue("good")).build()
            .run(runContextFactory.of(Map.of()));

        assertThat(output.getScoreId(), is("s-1"));
        verify(postRequestedFor(urlPathEqualTo("/api/public/scores")).withRequestBody(equalToJson("""
            [{"id":"s-1","traceId":"t1","observationId":"o1","name":"quality","value":0.9,"dataType":"NUMERIC","comment":"good"}]
            """)));
    }

    @Test
    void booleanAndCategoricalValuesAreTyped(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlPathEqualTo("/api/public/scores")).willReturn(aResponse().withStatus(202).withBody("{\"message\":\"Accepted\"}")));

        task(wm).value(Property.ofValue("true")).dataType(Property.ofValue(Create.DataType.BOOLEAN)).build().run(runContextFactory.of(Map.of()));
        task(wm).value(Property.ofValue("helpful")).dataType(Property.ofValue(Create.DataType.CATEGORICAL)).build().run(runContextFactory.of(Map.of()));

        verify(postRequestedFor(urlPathEqualTo("/api/public/scores")).withRequestBody(equalToJson("[{\"value\":1,\"dataType\":\"BOOLEAN\"}]", true, true)));
        verify(postRequestedFor(urlPathEqualTo("/api/public/scores")).withRequestBody(equalToJson("[{\"value\":\"helpful\",\"dataType\":\"CATEGORICAL\"}]", true, true)));
    }

    @Test
    void rejectsValueNotMatchingDataType(WireMockRuntimeInfo wm) {
        var task = task(wm).value(Property.ofValue("helpful")).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("NUMERIC"));
    }

    @Test
    void generatesScoreIdWhenNotSet(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlPathEqualTo("/api/public/scores")).willReturn(aResponse().withStatus(202).withBody("{\"message\":\"Accepted\"}")));

        var output = task(wm).value(Property.ofValue("1")).build().run(runContextFactory.of(Map.of()));

        assertThat(output.getScoreId().length(), is(36));
    }

    @Test
    void rejectedScoreFails(WireMockRuntimeInfo wm) {
        stubFor(post(urlPathEqualTo("/api/public/scores")).willReturn(aResponse().withStatus(207)
            .withBody("{\"accepted\":0,\"rejected\":1,\"errors\":[{\"id\":\"x\",\"error\":\"trace not found\"}]}")));

        var task = task(wm).value(Property.ofValue("1")).build();

        var e = assertThrows(IllegalStateException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getMessage(), containsString("trace not found"));
    }

    @Test
    void unauthorized(WireMockRuntimeInfo wm) {
        stubFor(post(urlPathEqualTo("/api/public/scores")).willReturn(aResponse().withStatus(401)));

        var task = task(wm).value(Property.ofValue("1")).build();

        var e = assertThrows(LangfuseApiException.class, () -> task.run(runContextFactory.of(Map.of())));
        assertThat(e.getStatus(), is(401));
    }
}
