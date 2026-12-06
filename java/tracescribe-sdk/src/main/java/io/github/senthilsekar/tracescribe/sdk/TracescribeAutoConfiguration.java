package io.github.senthilsekar.tracescribe.sdk;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;

/**
 * Plugs Tracescribe into OpenTelemetry SDK autoconfiguration (the {@code opentelemetry-sdk-extension-autoconfigure}
 * module, and starters built on it). Found through {@code ServiceLoader}: having this jar on the classpath is enough.
 * It wraps every configured span and log exporter and adds {@link TracescribeLogRecordProcessor} first.
 *
 * <p>Turn it off with {@code otel.tracescribe.enabled=false} (or {@code OTEL_TRACESCRIBE_ENABLED=false}).
 */
public final class TracescribeAutoConfiguration implements AutoConfigurationCustomizerProvider {
    /** Property that turns the integration off. */
    public static final String ENABLED_PROPERTY = "otel.tracescribe.enabled";

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addSpanExporterCustomizer((exporter, config) ->
            config.getBoolean(ENABLED_PROPERTY, true) ? TracescribeSpanExporter.wrap(exporter) : exporter);
        customizer.addLogRecordExporterCustomizer((exporter, config) ->
            config.getBoolean(ENABLED_PROPERTY, true) ? TracescribeLogRecordExporter.wrap(exporter) : exporter);
        customizer.addLoggerProviderCustomizer((builder, config) ->
            config.getBoolean(ENABLED_PROPERTY, true) ? builder.addLogRecordProcessorFirst(new TracescribeLogRecordProcessor()) : builder);
    }
}
