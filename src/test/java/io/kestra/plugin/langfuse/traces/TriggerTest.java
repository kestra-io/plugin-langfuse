package io.kestra.plugin.langfuse.traces;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.langfuse.TriggerTestContexts;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.removeAllMappings;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class TriggerTest {
    private static final String PATH = "/api/public/v2/observations";

    @Inject
    private RunContextFactory runContextFactory;

    private Trigger trigger(WireMockRuntimeInfo wm) {
        return trigger(wm, FetchType.FETCH, 10000);
    }

    private Trigger trigger(WireMockRuntimeInfo wm, FetchType fetchType, int maxObservations) {
        return Trigger.builder()
            .fetchType(Property.ofValue(fetchType))
            .maxObservations(Property.ofValue(maxObservations))
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"))
            .fromTimestamp(Property.ofValue(Instant.parse("2025-01-01T00:00:00Z")))
            .build();
    }

    private static String page(String... observations) {
        return "{\"data\":[" + String.join(",", observations) + "],\"meta\":{}}";
    }

    private static String trace(String id, String timestamp) {
        return "{\"id\":\"o-" + id + "\",\"traceId\":\"" + id + "\",\"startTime\":\"" + timestamp + "\",\"isRootObservation\":true,\"traceName\":\"chat\"}";
    }

    @Test
    void deliversNewTracesWithoutRefiring(WireMockRuntimeInfo wm) throws Exception {
        var t1 = trace("t1", "2025-01-01T10:00:00.000Z");
        var t2 = trace("t2", "2025-01-01T10:00:00.000Z");
        var t3 = trace("t3", "2025-01-01T11:00:00.000Z");

        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(t1, t2))).willSetStateTo("second"));
        // The inclusive fromStartTime returns the boundary traces again, in no guaranteed order
        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs("second")
            .willReturn(okJson(page(t3, t2, t1))).willSetStateTo("third"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("traces").whenScenarioStateIs("third")
            .willReturn(okJson(page(t3))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        var first = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(first.isPresent(), is(true));
        assertThat(first.get().getTrigger().getVariables().get("size"), is(2L));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));

        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("an already delivered trace must not re-fire", third.isPresent(), is(false));

        verify(getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("fromStartTime", matching("2025-01-01T09:45:00Z")).withQueryParam("isRootObservation", equalTo("true")));
    }

    @Test
    void emptyFirstPollDoesNotFire(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page())));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void capHitRetriesOnShorterWindowAndAdvancesWatermark(WireMockRuntimeInfo wm) throws Exception {
        var t1 = trace("t1", "2025-01-01T10:00:00.000Z");
        var t2 = trace("t2", "2025-01-01T10:00:01.000Z");
        var t3 = trace("t3", Instant.now().minusSeconds(3600).toString());

        // maxObservations is 2: the first view holds 3 observations, so it is incomplete and the window is halved
        stubFor(get(urlPathEqualTo(PATH)).inScenario("cap").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(t1, t2, t3))).willSetStateTo("halved"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("cap").whenScenarioStateIs("halved")
            .willReturn(okJson(page(t1, t2))).willSetStateTo("next"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("cap").whenScenarioStateIs("next")
            .willReturn(okJson(page(t3))).willSetStateTo("last"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("cap").whenScenarioStateIs("last")
            .willReturn(okJson(page())));

        var trigger = trigger(wm, FetchType.FETCH, 2);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        var first = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(first.isPresent(), is(true));
        assertThat(first.get().getTrigger().getVariables().get("size"), is(2L));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("the trace cut off by the window is delivered next, once", second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));

        verify(3, getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("toStartTime", matching(".+")));
        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(third.isPresent(), is(false));
    }

    @Test
    void rejectsFetchTypesThatLoseTraces(WireMockRuntimeInfo wm) {
        for (var type : new FetchType[] {FetchType.FETCH_ONE, FetchType.NONE}) {
            var trigger = trigger(wm, type, 1000);
            var ctx = TriggerTestContexts.of(runContextFactory, trigger);

            var e = assertThrows(IllegalArgumentException.class, () -> trigger.evaluate(ctx.getKey(), ctx.getValue()));
            assertThat(e.getMessage(), containsString("FETCH or STORE"));
        }
    }

    @Test
    void traceAtTheCutWindowEndMillisecondIsDeliveredOnce(WireMockRuntimeInfo wm) throws Exception {
        var t1 = trace("t1", "2025-01-01T10:00:00.000Z");
        var t2 = trace("t2", "2025-01-01T10:00:01.000Z");
        stubFor(get(urlPathEqualTo(PATH)).inScenario("edge").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(t1, t2, trace("t3", "2025-06-01T00:00:00.000Z")))).willSetStateTo("halved"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("edge").whenScenarioStateIs("halved")
            .willReturn(okJson(page(t1, t2))));

        var trigger = trigger(wm, FetchType.FETCH, 2);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        var first = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(first.get().getTrigger().getVariables().get("size"), is(2L));

        var windowEnds = findAll(getRequestedFor(urlPathEqualTo(PATH))).stream()
            .map(request -> request.queryParameter("toStartTime").firstValue())
            .toList();
        var cutWindowEnd = windowEnds.getLast();
        assertThat("window bounds are whole milliseconds", cutWindowEnd.matches(".*T\\d\\d:\\d\\d:\\d\\d(\\.\\d{1,3})?Z"), is(true));

        // A trace starting exactly on the cut window end is excluded by that window (end is exclusive) and must come next.
        removeAllMappings();
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page(trace("t4", cutWindowEnd)))));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));

        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("delivered once", third.isPresent(), is(false));
    }

    @Test
    void traceThatEndsAfterAnEarlierPollIsStillDelivered(WireMockRuntimeInfo wm) throws Exception {
        // A root observation only shows up once it ended: its start time is older than the previous poll.
        stubFor(get(urlPathEqualTo(PATH)).inScenario("long-run").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page())).willSetStateTo("ended"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("long-run").whenScenarioStateIs("ended")
            .willReturn(okJson(page(trace("long", "2025-01-01T10:00:00.000Z")))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat(second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));
    }

    private static String observation(String id, String traceId, String timestamp) {
        return "{\"id\":\"" + id + "\",\"traceId\":\"" + traceId + "\",\"startTime\":\"" + timestamp + "\",\"isRootObservation\":true,\"traceName\":\"chat\"}";
    }

    @Test
    void traceVisibleAfterALaterStartingOneIsStillDelivered(WireMockRuntimeInfo wm) throws Exception {
        var late = trace("late", "2025-01-01T10:55:00.000Z");
        var newer = trace("newer", "2025-01-01T11:00:00.000Z");
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(newer))).willSetStateTo("visible"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late").whenScenarioStateIs("visible")
            .willReturn(okJson(page(newer, late))).willSetStateTo("done"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late").whenScenarioStateIs("done")
            .willReturn(okJson(page(newer, late))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("size"), is(1L));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("the trace older than the watermark is delivered through the overlap", second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));
        assertThat(windowParameter("fromStartTime"), is(Instant.parse("2025-01-01T10:45:00Z")));

        assertThat("both are delivered now", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void traceWithTwoRootsIsDeliveredOnce(WireMockRuntimeInfo wm) throws Exception {
        var first = observation("root-a", "t1", "2025-01-01T10:00:00.000Z");
        var second = observation("root-b", "t1", "2025-01-01T10:00:30.000Z");
        stubFor(get(urlPathEqualTo(PATH)).inScenario("roots").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(first))).willSetStateTo("both"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("roots").whenScenarioStateIs("both")
            .willReturn(okJson(page(second, first))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(true));
        assertThat("the second root must not fire the trace again", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void deliveredIdsOlderThanTheOverlapArePruned(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).inScenario("prune").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(trace("old", "2025-01-01T10:00:00.000Z")))).willSetStateTo("newer"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("prune").whenScenarioStateIs("newer")
            .willReturn(okJson(page(trace("new", "2025-01-01T11:00:00.000Z")))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);
        trigger.evaluate(ctx.getKey(), ctx.getValue());
        trigger.evaluate(ctx.getKey(), ctx.getValue());

        var key = "langfuse_traces_" + ctx.getValue().getFlowId().length() + "_" + ctx.getValue().getFlowId() + "_" + trigger.getId().length() + "_" + trigger.getId();
        var state = ctx.getKey().getRunContext().namespaceKv(ctx.getValue().getNamespace()).getValue(key).orElseThrow().value().toString();
        assertThat(state, containsString("\"new\""));
        assertThat(state.contains("\"old\""), is(false));
    }

    @Test
    void overlapNeverReadsBeforeTheStartingPoint(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page(trace("t1", "2025-01-01T00:05:00.000Z")))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);
        trigger.evaluate(ctx.getKey(), ctx.getValue());
        trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat(windowParameter("fromStartTime"), is(Instant.parse("2025-01-01T00:00:00Z")));
    }

    @Test
    void traceWithTwoRootsIsNotFiredAgainWhenTheWindowStartsBetweenItsRoots(WireMockRuntimeInfo wm) throws Exception {
        var a = observation("root-a", "t1", "2025-01-01T10:00:00.000Z");
        var b = observation("root-b", "t1", "2025-01-01T10:00:30.000Z");
        var next = trace("t2", "2025-01-01T10:15:15.000Z");
        stubFor(get(urlPathEqualTo(PATH)).inScenario("roots-window").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(a))).willSetStateTo("second"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("roots-window").whenScenarioStateIs("second")
            .willReturn(okJson(page(a, b, next))).willSetStateTo("third"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("roots-window").whenScenarioStateIs("third")
            .willReturn(okJson(page(b, next))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("size"), is(1L));
        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("size"), is(1L));
        assertThat("the trace must not fire again", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void lateSecondRootOfADeliveredTraceDoesNotFireItAgainAfterAnotherTrace(WireMockRuntimeInfo wm) throws Exception {
        var a = observation("root-a", "t1", "2025-01-01T10:00:00.000Z");
        var late = observation("root-b", "t1", "2025-01-01T10:05:00.000Z");
        var next = trace("t2", "2025-01-01T10:17:00.000Z");
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late-root").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(a))).willSetStateTo("second"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late-root").whenScenarioStateIs("second")
            .willReturn(okJson(page(a, next))).willSetStateTo("third"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("late-root").whenScenarioStateIs("third")
            .willReturn(okJson(page(late, next))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("size"), is(1L));
        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("size"), is(1L));
        assertThat("the late root must not fire the first trace again", trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void raisingTheOverlapDoesNotReadBeforeThePreviousOverlap(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).inScenario("raise").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page(trace("t1", "2025-01-01T10:00:00.000Z")))).willSetStateTo("second"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("raise").whenScenarioStateIs("second")
            .willReturn(okJson(page(trace("t2", "2025-01-01T10:40:00.000Z")))).willSetStateTo("third"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("raise").whenScenarioStateIs("third")
            .willReturn(okJson(page(trace("t1", "2025-01-01T10:00:00.000Z"), trace("t2", "2025-01-01T10:40:00.000Z")))));

        var trigger = trigger(wm);
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);
        trigger.evaluate(ctx.getKey(), ctx.getValue());
        trigger.evaluate(ctx.getKey(), ctx.getValue());

        var raised = plainTrigger(wm).id(trigger.getId())
            .fromTimestamp(Property.ofValue(Instant.parse("2025-01-01T00:00:00Z")))
            .overlap(Property.ofValue(Duration.ofHours(1)))
            .build();
        // the default overlap is 15 minutes: the window must start there, not 1 hour before the watermark
        assertThat("no old trace is delivered again", raised.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
        assertThat(windowParameter("fromStartTime"), is(Instant.parse("2025-01-01T10:25:00Z")));
    }

    @Test
    void overlapAboveTheCapIsRejected(WireMockRuntimeInfo wm) {
        var trigger = plainTrigger(wm).overlap(Property.ofValue(Duration.ofHours(2))).build();
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        var e = assertThrows(IllegalArgumentException.class, () -> trigger.evaluate(ctx.getKey(), ctx.getValue()));
        assertThat(e.getMessage(), containsString("PT1H"));
    }

    private Trigger.TriggerBuilder<?, ?> plainTrigger(WireMockRuntimeInfo wm) {
        return Trigger.builder()
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .host(Property.ofValue(wm.getHttpBaseUrl()))
            .publicKey(Property.ofValue("pk"))
            .secretKey(Property.ofValue("sk"));
    }

    private static Instant windowParameter(String name) {
        return Instant.parse(findAll(getRequestedFor(urlPathEqualTo(PATH))).getLast().queryParameter(name).firstValue());
    }

    @Test
    void traceRunningAtAPollIsDeliveredLaterAndNewerTracesAreNotReadYet(WireMockRuntimeInfo wm) throws Exception {
        var running = trace("running", Instant.now().minusSeconds(8 * 60).toString());
        // poll 1: "running" has not ended so Langfuse does not show it yet
        stubFor(get(urlPathEqualTo(PATH)).inScenario("settle").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson(page())).willSetStateTo("ended"));
        stubFor(get(urlPathEqualTo(PATH)).inScenario("settle").whenScenarioStateIs("ended")
            .willReturn(okJson(page(running))));

        var trigger = plainTrigger(wm).fromTimestamp(Property.ofValue(Instant.now().minusSeconds(3600))).build();
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
        var newerTraceStart = Instant.now().minusSeconds(2 * 60);
        assertThat("a trace newer than settleDelay is not read yet", windowParameter("toStartTime").isBefore(newerTraceStart.minusSeconds(120)), is(true));

        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        assertThat("the trace delivered once it ended, it was not skipped by the watermark", second.isPresent(), is(true));
        assertThat(second.get().getTrigger().getVariables().get("size"), is(1L));
    }

    @Test
    void settleDelayZeroReadsUpToNow(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page())));

        var trigger = plainTrigger(wm).settleDelay(Property.ofValue(Duration.ZERO)).fromTimestamp(Property.ofValue(Instant.now().minusSeconds(3600))).build();
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat(Duration.between(windowParameter("toStartTime"), Instant.now()).abs().compareTo(Duration.ofSeconds(10)) < 0, is(true));
    }

    @Test
    void firstPollWindowIsNeverInvertedWhenSettleDelayExceedsTheInterval(WireMockRuntimeInfo wm) throws Exception {
        stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(page())));

        var trigger = plainTrigger(wm).settleDelay(Property.ofValue(Duration.ofMinutes(30))).interval(Duration.ofMinutes(1)).build();
        var ctx = TriggerTestContexts.of(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());

        var from = windowParameter("fromStartTime");
        var to = windowParameter("toStartTime");
        assertThat(Duration.between(from, to), is(Duration.ofMinutes(1)));
        assertThat(Duration.between(to, Instant.now()).toMinutes() >= 29, is(true));
    }
}
