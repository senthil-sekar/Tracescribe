package io.github.senthilsekar.tracescribe.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.senthilsekar.tracescribe.Scribe;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Autoconfiguration end to end: the jar on the classpath is all it takes. */
class AutoConfigurationTest {
    @BeforeEach
    @AfterEach
    void clear() {
        Scribe.setOpenTelemetry(null);
    }

    private static OpenTelemetrySdk autoconfigure(boolean enabled) {
        Map<String, String> props = new HashMap<>();
        props.put("otel.traces.exporter", "memory");
        props.put("otel.logs.exporter", "memory");
        props.put("otel.metrics.exporter", "none");
        props.put("otel.service.name", "claims-api");
        props.put(TracescribeAutoConfiguration.ENABLED_PROPERTY, Boolean.toString(enabled));
        return AutoConfiguredOpenTelemetrySdk.builder()
            .addPropertiesSupplier(() -> props)
            .disableShutdownHook()
            .build()
            .getOpenTelemetrySdk();
    }

    @Test
    void isFoundThroughServiceLoader() {
        assertTrue(StreamSupport.stream(ServiceLoader.load(AutoConfigurationCustomizerProvider.class).spliterator(), false)
            .anyMatch(p -> p instanceof TracescribeAutoConfiguration));
    }

    @Test
    void wrapsExportersAndTagsLogs() {
        try (OpenTelemetrySdk sdk = autoconfigure(true)) {
            Scribe.setOpenTelemetry(sdk);
            Scribe.run("claim.fnol.submit", null, op -> {
                Span http = sdk.getTracer("http-client").spanBuilder("GET /decode")
                    .setAttribute("http.response.status_code", 504L).startSpan();
                http.setStatus(StatusCode.ERROR);
                http.end();
                sdk.getLogsBridge().get("claims").logRecordBuilder().setBody("decoder slow for jane@example.com").emit();
            });
            sdk.getSdkTracerProvider().forceFlush().join(10, TimeUnit.SECONDS);
            sdk.getSdkLoggerProvider().forceFlush().join(10, TimeUnit.SECONDS);

            SpanData http = MemoryExporters.spans.getFinishedSpanItems().stream()
                .filter(s -> s.getName().equals("GET /decode")).findFirst().get();
            assertEquals("dependency.timeout",
                http.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS)));
            LogRecordData log = MemoryExporters.logs.getFinishedLogRecordItems().get(0);
            assertEquals("claim.fnol.submit", log.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.INTENT)));
            assertEquals("decoder slow for [REDACTED:email]", log.getBodyValue().asString());
        }
    }

    @Test
    void canBeTurnedOff() {
        try (OpenTelemetrySdk sdk = autoconfigure(false)) {
            Span s = sdk.getTracer("http-client").spanBuilder("GET /decode")
                .setAttribute("http.response.status_code", 504L).startSpan();
            s.setStatus(StatusCode.ERROR);
            s.end();
            sdk.getSdkTracerProvider().forceFlush().join(10, TimeUnit.SECONDS);

            SpanData out = MemoryExporters.spans.getFinishedSpanItems().get(0);
            assertNull(out.getAttributes().get(AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS)));
        }
    }
}
