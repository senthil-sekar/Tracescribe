package io.github.senthilsekar.tracescribe;

import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.github.senthilsekar.tracescribe.semconv.TracescribeMetrics;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;

/**
 * {@code tracescribe.operation.count} and {@code .duration}. Looked up on each use rather than cached: the SDK
 * already caches instruments, and a cache here would outlive a meter provider that is replaced or reset (as test
 * extensions do), silently dropping measurements.
 */
final class Instruments {
    private static final AttributeKey<String> INTENT = AttributeKey.stringKey(TracescribeAttributes.INTENT);
    private static final AttributeKey<String> STATUS = AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS);
    private static final AttributeKey<String> FAILURE_CLASS = AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS);

    private final LongCounter count;
    private final DoubleHistogram duration;

    private Instruments(OpenTelemetry otel) {
        Meter meter = otel.meterBuilder(TracescribeMetrics.METER_NAME)
            .setInstrumentationVersion(TracescribeAttributes.SCHEMA_VERSION_VALUE)
            .build();
        count = meter.counterBuilder(TracescribeMetrics.OPERATION_COUNT)
            .setUnit(TracescribeMetrics.OPERATION_COUNT_UNIT)
            .setDescription("Number of completed intent operations.")
            .build();
        duration = meter.histogramBuilder(TracescribeMetrics.OPERATION_DURATION)
            .setUnit(TracescribeMetrics.OPERATION_DURATION_UNIT)
            .setDescription("Duration of completed intent operations.")
            .build();
    }

    static void record(OpenTelemetry otel, String intent, String status, String failureClass, double seconds) {
        Instruments i = new Instruments(otel);
        Attributes durationAttributes = Attributes.of(INTENT, intent, STATUS, status);
        Attributes countAttributes = failureClass == null
            ? durationAttributes
            : durationAttributes.toBuilder().put(FAILURE_CLASS, failureClass).build();
        i.count.add(1, countAttributes);
        i.duration.record(seconds, durationAttributes);
    }
}
