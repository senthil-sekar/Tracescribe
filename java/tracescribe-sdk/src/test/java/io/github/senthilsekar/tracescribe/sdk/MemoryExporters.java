package io.github.senthilsekar.tracescribe.sdk;

import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.autoconfigure.spi.logs.ConfigurableLogRecordExporterProvider;
import io.opentelemetry.sdk.autoconfigure.spi.traces.ConfigurableSpanExporterProvider;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;

/**
 * "memory" exporters for autoconfiguration tests: otel.traces.exporter=memory, otel.logs.exporter=memory. Each SDK
 * gets fresh ones, since closing an SDK shuts its exporters down.
 */
public final class MemoryExporters {
    static volatile InMemorySpanExporter spans = InMemorySpanExporter.create();
    static volatile InMemoryLogRecordExporter logs = InMemoryLogRecordExporter.create();

    private MemoryExporters() {
    }

    /** Span exporter provider. */
    public static final class Spans implements ConfigurableSpanExporterProvider {
        @Override
        public SpanExporter createExporter(ConfigProperties config) {
            spans = InMemorySpanExporter.create();
            return spans;
        }

        @Override
        public String getName() {
            return "memory";
        }
    }

    /** Log record exporter provider. */
    public static final class Logs implements ConfigurableLogRecordExporterProvider {
        @Override
        public LogRecordExporter createExporter(ConfigProperties config) {
            logs = InMemoryLogRecordExporter.create();
            return logs;
        }

        @Override
        public String getName() {
            return "memory";
        }
    }
}
