package io.kestra.plugin.langfuse;

import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

@KestraTest(startRunner = true)
@WireMockTest(httpPort = 18098)
class RunnerTest {
    @BeforeEach
    void stubs() {
        stubFor(get(urlPathEqualTo("/api/public/v2/observations")).willReturn(okJson("""
            {"data":[{"id":"o1","traceId":"t1","startTime":"2025-01-01T10:00:00Z","traceName":"chat"}],"meta":{}}
            """)));
        stubFor(post(urlPathEqualTo("/api/public/scores")).willReturn(aResponse().withStatus(202).withBody("{\"message\":\"Accepted\"}")));
    }

    @Test
    @ExecuteFlow("sanity-checks/langfuse_score_traces.yaml")
    void langfuseScoreTraces(Execution execution) {
        assertThat(execution.getTaskRunList(), hasSize(3));
        assertThat(execution.getState().getCurrent(), is(State.Type.SUCCESS));
    }
}
