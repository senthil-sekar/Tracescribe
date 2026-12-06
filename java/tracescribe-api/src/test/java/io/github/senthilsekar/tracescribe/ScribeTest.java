package io.github.senthilsekar.tracescribe;

import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.github.senthilsekar.tracescribe.semconv.TracescribeEvents;
import io.github.senthilsekar.tracescribe.semconv.TracescribeMetrics;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class ScribeTest {
    @RegisterExtension
    static final OpenTelemetryExtension otel = OpenTelemetryExtension.create();

    @BeforeEach
    void useTestSdk() {
        Scribe.setOpenTelemetry(otel.getOpenTelemetry());
    }

    @AfterEach
    void reset() {
        Scribe.setOpenTelemetry(null);
        TracescribeRedaction.setDefault(new DefaultRedactor());
    }

    private SpanData onlySpan() {
        List<SpanData> spans = otel.getSpans();
        assertEquals(1, spans.size(), spans.toString());
        return spans.get(0);
    }

    private static String attr(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    @Test
    void callRecordsSuccessWhenTheBodyReturns() {
        String number = Scribe.call("claim.fnol.submit", "claim accepted with a claim number", op -> {
            op.withContext("claim_id", "CLM-1");
            return "C-42";
        });

        assertEquals("C-42", number);
        SpanData span = onlySpan();
        assertThat(span)
            .hasName("claim.fnol.submit")
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.INTENT), "claim.fnol.submit")
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.OUTCOME_EXPECTED), "claim accepted with a claim number")
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS), "success")
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.OUTCOME_MATCHED), true)
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.SCHEMA_VERSION), TracescribeAttributes.SCHEMA_VERSION_VALUE)
            .hasAttribute(AttributeKey.stringKey("tracescribe.context.claim_id"), "CLM-1");
        assertEquals("Tracescribe", span.getInstrumentationScopeInfo().getName());
    }

    @Test
    void explicitOutcomeInTheBodyWins() {
        Scribe.run("coverage.check", "collision coverage on the reported vehicle", op ->
            op.mismatch("coverage on another vehicle", "fallback VIN used"));

        SpanData span = onlySpan();
        assertThat(span)
            .hasStatus(io.opentelemetry.sdk.trace.data.StatusData.unset())
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS), "failure")
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.OUTCOME_MATCHED), false)
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS), "semantic")
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.FAILURE_REASON), "fallback VIN used");
    }

    @Test
    void thrownExceptionsAreClassifiedRedactedAndRethrownTyped() {
        // The checked exception type flows through: this test only compiles because E is inferred as SocketTimeoutException.
        SocketTimeoutException thrown = assertThrows(SocketTimeoutException.class, () ->
            Scribe.call("vin.decode", "VIN decoded", op -> {
                throw new SocketTimeoutException("decoder for jane.doe@example.com timed out");
            }));
        assertEquals("decoder for jane.doe@example.com timed out", thrown.getMessage());

        SpanData span = onlySpan();
        assertThat(span)
            .hasStatus(io.opentelemetry.sdk.trace.data.StatusData.create(StatusCode.ERROR, "decoder for [REDACTED:email] timed out"))
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS), "dependency.timeout")
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.FAILURE_INFERRED), true)
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.FAILURE_RETRYABLE), true)
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.REDACTED), true);
        EventData exception = span.getEvents().get(0);
        assertEquals("exception", exception.getName());
        assertEquals("java.net.SocketTimeoutException", exception.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertEquals("decoder for [REDACTED:email] timed out", exception.getAttributes().get(AttributeKey.stringKey("exception.message")));
        String stack = exception.getAttributes().get(AttributeKey.stringKey("exception.stacktrace"));
        assertTrue(stack.startsWith("java.net.SocketTimeoutException\n\tat "), stack);
        assertFalse(stack.contains("jane.doe"), "stack traces must not repeat the message");
    }

    @Test
    void anOperationClosedWithoutAnOutcomeIsUnknown() {
        try (ScribeOperation op = Scribe.begin("policy.lookup")) {
            op.hint("usually a replica lag issue");
        }
        SpanData span = onlySpan();
        assertEquals("unknown", attr(span, TracescribeAttributes.OUTCOME_STATUS));
        assertEquals(TracescribeEvents.HINT, span.getEvents().get(0).getName());
    }

    @Test
    void manualFailureWithTryWithResources() {
        try (ScribeOperation op = Scribe.operation("payment.refund.issue").kind(SpanKind.SERVER).start()) {
            op.fail("validation", "refund exceeds the paid amount", false);
        }
        assertThat(onlySpan())
            .hasKind(SpanKind.SERVER)
            .hasStatus(io.opentelemetry.sdk.trace.data.StatusData.create(StatusCode.ERROR, "refund exceeds the paid amount"))
            .hasAttribute(AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS), "failure")
            .hasAttribute(AttributeKey.booleanKey(TracescribeAttributes.FAILURE_RETRYABLE), false);
    }

    @Test
    void contextValuesAreRedactedAndTyped() {
        try (ScribeOperation op = Scribe.begin("claim.fnol.submit")) {
            op.withContext("reporter_email", "jane.doe@example.com")
                .withContext("email", "anything")
                .withContext("vehicles", 2)
                .withContext("expedited", true)
                .withContext("state", "CA")
                .withContext("ignored", null)
                .succeed();
        }
        SpanData span = onlySpan();
        Attributes a = span.getAttributes();
        assertEquals("[REDACTED:email]", a.get(AttributeKey.stringKey("tracescribe.context.reporter_email")));
        assertEquals("[REDACTED]", a.get(AttributeKey.stringKey("tracescribe.context.email")));
        assertEquals(2L, a.get(AttributeKey.longKey("tracescribe.context.vehicles")));
        assertEquals(true, a.get(AttributeKey.booleanKey("tracescribe.context.expedited")));
        assertEquals("CA", a.get(AttributeKey.stringKey("tracescribe.context.state")));
        assertNull(a.get(AttributeKey.stringKey("tracescribe.context.ignored")));
        assertEquals(true, a.get(AttributeKey.booleanKey(TracescribeAttributes.REDACTED)));
        assertEquals(Arrays.asList("tracescribe.context.reporter_email", "tracescribe.context.email"),
            a.get(AttributeKey.stringArrayKey(TracescribeAttributes.REDACTED_KEYS)));
    }

    @Test
    void decisionsCarryTheirAlternatives() {
        Scribe.run("claim.fnol.submit", null, op ->
            op.decide("vin.fallback", "first_vehicle_on_policy", Arrays.asList("retry_decoder", "ask_claimant"),
                "decoder timed out"));

        EventData decision = onlySpan().getEvents().get(0);
        assertEquals(TracescribeEvents.DECISION, decision.getName());
        Attributes a = decision.getAttributes();
        assertEquals("vin.fallback", a.get(AttributeKey.stringKey(TracescribeEvents.DECISION_NAME)));
        assertEquals("first_vehicle_on_policy", a.get(AttributeKey.stringKey(TracescribeEvents.DECISION_CHOSEN)));
        assertEquals(Arrays.asList("retry_decoder", "ask_claimant"),
            a.get(AttributeKey.stringArrayKey(TracescribeEvents.DECISION_ALTERNATIVES)));
        assertEquals("decoder timed out", a.get(AttributeKey.stringKey(TracescribeEvents.DECISION_RATIONALE)));
    }

    @Test
    @SuppressWarnings("try")
    void theIntentIsVisibleToNestedCodeThroughTheContext() {
        assertNull(Scribe.currentIntent());
        Scribe.run("claim.fnol.submit", null, outer -> {
            Span child = otel.getOpenTelemetry().getTracer("test").spanBuilder("GET /policy").startSpan();
            try (Scope ignored = child.makeCurrent()) {
                assertEquals("claim.fnol.submit", Scribe.currentIntent());
                Scribe.run("coverage.check", null, inner -> assertEquals("coverage.check", Scribe.currentIntent()));
                assertEquals("claim.fnol.submit", Scribe.currentIntent());
            } finally {
                child.end();
            }
        });
        assertNull(Scribe.currentIntent());

        List<SpanData> spans = otel.getSpans();
        SpanData outer = spans.stream().filter(s -> s.getName().equals("claim.fnol.submit")).findFirst().get();
        SpanData inner = spans.stream().filter(s -> s.getName().equals("coverage.check")).findFirst().get();
        SpanData http = spans.stream().filter(s -> s.getName().equals("GET /policy")).findFirst().get();
        assertEquals(outer.getSpanId(), http.getParentSpanId());
        assertEquals(http.getSpanId(), inner.getParentSpanId());
    }

    @Test
    void linksCarryAReason() {
        Span earlier = otel.getOpenTelemetry().getTracer("test").spanBuilder("claim.intake.receive").startSpan();
        earlier.end();
        Scribe.operation("claim.fnol.retry").link(earlier.getSpanContext(), "retry_of").run(op -> op.succeed());

        SpanData retry = otel.getSpans().stream().filter(s -> s.getName().equals("claim.fnol.retry")).findFirst().get();
        assertEquals(1, retry.getLinks().size());
        assertEquals("retry_of", retry.getLinks().get(0).getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.LINK_REASON)));
    }

    @Test
    void metricsCountOperationsByIntentOutcomeAndFailureClass() {
        Scribe.run("coverage.check", null, op -> op.mismatch("wrong vehicle"));
        Scribe.run("coverage.check", null, op -> op.succeed());

        MetricData count = otel.getMetrics().stream()
            .filter(m -> m.getName().equals(TracescribeMetrics.OPERATION_COUNT)).findFirst().get();
        assertEquals("{operation}", count.getUnit());
        LongPointData semantic = count.getLongSumData().getPoints().stream()
            .filter(p -> "semantic".equals(p.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS))))
            .findFirst().get();
        assertEquals(1, semantic.getValue());
        assertEquals("failure", semantic.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS)));
        assertEquals(2, count.getLongSumData().getPoints().size());

        MetricData duration = otel.getMetrics().stream()
            .filter(m -> m.getName().equals(TracescribeMetrics.OPERATION_DURATION)).findFirst().get();
        assertEquals("s", duration.getUnit());
    }

    @Test
    void blankIntentsAndKeysAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Scribe.begin(" "));
        try (ScribeOperation op = Scribe.begin("x.y")) {
            assertThrows(IllegalArgumentException.class, () -> op.withContext("", "v"));
        }
    }

    @Test
    void closeIsIdempotent() {
        ScribeOperation op = Scribe.begin("x.y");
        op.close();
        op.close();
        assertEquals(1, otel.getSpans().size());
    }

    @Test
    void customDefaultRedactorIsUsed() {
        TracescribeRedaction.setDefault((key, value) -> key.equals("policy_id") ? "***" : value);
        Scribe.run("policy.lookup", null, op -> op.withContext("policy_id", "PA-1").withContext("state", "CA"));
        Attributes a = onlySpan().getAttributes();
        assertEquals("***", a.get(AttributeKey.stringKey("tracescribe.context.policy_id")));
        assertEquals("CA", a.get(AttributeKey.stringKey("tracescribe.context.state")));
    }
}
