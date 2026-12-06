package io.github.senthilsekar.tracescribe.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.senthilsekar.tracescribe.DefaultRedactor;
import io.github.senthilsekar.tracescribe.Scribe;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TracescribeSdkTest {
    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final InMemoryLogRecordExporter logs = InMemoryLogRecordExporter.create();
    private OpenTelemetrySdk sdk;
    private Tracer tracer;

    @BeforeEach
    void setUp() {
        sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(TracescribeSpanExporter.wrap(spans)))
                .build())
            .setLoggerProvider(SdkLoggerProvider.builder()
                .addLogRecordProcessor(SimpleLogRecordProcessor.create(TracescribeLogRecordExporter.wrap(logs)))
                .addLogRecordProcessorFirst(new TracescribeLogRecordProcessor())
                .build())
            .build();
        tracer = sdk.getTracer("http-client");
        Scribe.setOpenTelemetry(sdk);
    }

    @AfterEach
    void tearDown() {
        Scribe.setOpenTelemetry(null);
        sdk.close();
    }

    private SpanData span(String name) {
        return spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).findFirst().get();
    }

    private static String str(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private static Boolean bool(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.booleanKey(key));
    }

    @Test
    void infersFailureClassFromHttpStatusOnOtherInstrumentation() {
        Span s = tracer.spanBuilder("GET /decode").setAttribute("http.response.status_code", 503L).startSpan();
        s.setStatus(StatusCode.ERROR, "upstream unavailable");
        s.end();

        SpanData out = span("GET /decode");
        assertEquals("dependency", str(out, TracescribeAttributes.FAILURE_CLASS));
        assertEquals(true, bool(out, TracescribeAttributes.FAILURE_INFERRED));
        assertEquals(true, bool(out, TracescribeAttributes.FAILURE_RETRYABLE));
        assertEquals("upstream unavailable", str(out, TracescribeAttributes.FAILURE_REASON));
        assertEquals(out.getAttributes().size(), out.getTotalAttributeCount());
    }

    @Test
    void infersFromExceptionEventsErrorTypeAndToolCalls() {
        Span a = tracer.spanBuilder("read").startSpan();
        a.recordException(new SocketTimeoutException("read timed out"));
        a.setStatus(StatusCode.ERROR);
        a.end();
        Span b = tracer.spanBuilder("call").setAttribute("error.type", "timeout").startSpan();
        b.setStatus(StatusCode.ERROR);
        b.end();
        Span c = tracer.spanBuilder("execute_tool decode_vin").setAttribute("gen_ai.operation.name", "execute_tool").startSpan();
        c.setStatus(StatusCode.ERROR);
        c.end();
        Span d = tracer.spanBuilder("mystery").startSpan();
        d.setStatus(StatusCode.ERROR);
        d.end();

        assertEquals("dependency.timeout", str(span("read"), TracescribeAttributes.FAILURE_CLASS));
        assertEquals("dependency.timeout", str(span("call"), TracescribeAttributes.FAILURE_CLASS));
        assertEquals("dependency", str(span("execute_tool decode_vin"), TracescribeAttributes.FAILURE_CLASS));
        assertEquals("unknown", str(span("mystery"), TracescribeAttributes.FAILURE_CLASS));
    }

    @Test
    void leavesExplicitClassesAndHealthySpansAlone() {
        Span s = tracer.spanBuilder("set").setAttribute(TracescribeAttributes.FAILURE_CLASS, "validation").startSpan();
        s.setStatus(StatusCode.ERROR);
        s.end();
        Span ok = tracer.spanBuilder("ok").setAttribute("http.response.status_code", 200L).startSpan();
        ok.end();

        assertEquals("validation", str(span("set"), TracescribeAttributes.FAILURE_CLASS));
        assertNull(bool(span("set"), TracescribeAttributes.FAILURE_INFERRED));
        assertNull(str(span("ok"), TracescribeAttributes.FAILURE_CLASS));
        SpanData healthy = spans.getFinishedSpanItems().stream().filter(x -> x.getName().equals("ok")).findFirst().get();
        assertSame(healthy, TracescribeSpanExporter.enrich(healthy, new DefaultRedactor()));
    }

    @Test
    void defaultsOutcomeAndRedactsContextOnSpansSetByHand() {
        Span s = tracer.spanBuilder("claim.fnol.submit")
            .setAttribute(TracescribeAttributes.INTENT, "claim.fnol.submit")
            .setAttribute("tracescribe.context.reporter_email", "jane.doe@example.com")
            .setAttribute("tracescribe.context.claim_id", "CLM-1")
            .setAttribute("note", "jane.doe@example.com is not a context value")
            .startSpan();
        s.end();

        SpanData out = span("claim.fnol.submit");
        assertEquals("unknown", str(out, TracescribeAttributes.OUTCOME_STATUS));
        assertEquals("[REDACTED:email]", str(out, "tracescribe.context.reporter_email"));
        assertEquals("CLM-1", str(out, "tracescribe.context.claim_id"));
        assertEquals("jane.doe@example.com is not a context value", str(out, "note"));
        assertEquals(true, bool(out, TracescribeAttributes.REDACTED));
        assertEquals(Arrays.asList("tracescribe.context.reporter_email"),
            out.getAttributes().get(AttributeKey.stringArrayKey(TracescribeAttributes.REDACTED_KEYS)));
    }

    @Test
    void scribeSpansPassThroughUnchanged() {
        Scribe.run("claim.fnol.submit", "claim accepted", op -> op.succeed());
        SpanData out = span("claim.fnol.submit");
        assertEquals("success", str(out, TracescribeAttributes.OUTCOME_STATUS));
        assertNull(str(out, TracescribeAttributes.FAILURE_CLASS));
    }

    @Test
    @SuppressWarnings("try")
    void logsCarryTheIntentAndAreRedacted() {
        Scribe.run("claim.fnol.submit", null, op -> {
            Span http = tracer.spanBuilder("GET /policy").startSpan();
            try (Scope ignored = http.makeCurrent()) {
                sdk.getLogsBridge().get("claims").logRecordBuilder()
                    .setSeverity(Severity.WARN)
                    .setBody("could not reach jane.doe@example.com")
                    .setAttribute(AttributeKey.stringKey("adjuster"), "adj@insurer.com")
                    .setAttribute(AttributeKey.stringKey("policy_id"), "PA-1")
                    .emit();
            } finally {
                http.end();
            }
        });
        sdk.getLogsBridge().get("claims").logRecordBuilder().setBody("outside any operation").emit();

        LogRecordData inside = logs.getFinishedLogRecordItems().get(0);
        assertEquals("claim.fnol.submit", inside.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.INTENT)));
        assertEquals("could not reach [REDACTED:email]", inside.getBodyValue().asString());
        assertEquals("[REDACTED:email]", inside.getAttributes().get(AttributeKey.stringKey("adjuster")));
        assertEquals("PA-1", inside.getAttributes().get(AttributeKey.stringKey("policy_id")));
        assertEquals(true, inside.getAttributes().get(AttributeKey.booleanKey(TracescribeAttributes.REDACTED)));
        assertEquals(span("GET /policy").getSpanId(), inside.getSpanContext().getSpanId());

        LogRecordData outside = logs.getFinishedLogRecordItems().get(1);
        assertNull(outside.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.INTENT)));
        assertSame(outside, TracescribeLogRecordExporter.redact(outside, new DefaultRedactor()));
    }

    @Test
    void wrappingIsIdempotent() {
        SpanExporter wrapped = TracescribeSpanExporter.wrap(spans);
        assertSame(wrapped, TracescribeSpanExporter.wrap(wrapped));
        LogRecordExporter wrappedLogs = TracescribeLogRecordExporter.wrap(logs);
        assertSame(wrappedLogs, TracescribeLogRecordExporter.wrap(wrappedLogs));
    }
}
