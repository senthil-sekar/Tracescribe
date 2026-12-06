package io.github.senthilsekar.tracescribe.sdk;

import io.github.senthilsekar.tracescribe.Redactor;
import io.github.senthilsekar.tracescribe.TracescribeRedaction;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.common.ValueType;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.logs.data.Body;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Wraps a {@link LogRecordExporter} and redacts PII-shaped values from log bodies and string attributes before
 * export, marking changed records with {@code tracescribe.redacted}. The exporter does this rather than a processor
 * because OpenTelemetry Java processors can't rewrite a log body.
 */
public final class TracescribeLogRecordExporter implements LogRecordExporter {
    private static final AttributeKey<Boolean> REDACTED = AttributeKey.booleanKey(TracescribeAttributes.REDACTED);

    private final LogRecordExporter delegate;
    private final Redactor redactor;

    private TracescribeLogRecordExporter(LogRecordExporter delegate, Redactor redactor) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.redactor = redactor;
    }

    /** Wraps {@code delegate}, redacting with {@link TracescribeRedaction#getDefault()}. */
    public static LogRecordExporter wrap(LogRecordExporter delegate) {
        return wrap(delegate, null);
    }

    /** Wraps {@code delegate}, redacting with {@code redactor} (the default when null). */
    public static LogRecordExporter wrap(LogRecordExporter delegate, Redactor redactor) {
        return delegate instanceof TracescribeLogRecordExporter ? delegate : new TracescribeLogRecordExporter(delegate, redactor);
    }

    @Override
    public CompletableResultCode export(Collection<LogRecordData> logs) {
        Redactor r = redactor != null ? redactor : TracescribeRedaction.getDefault();
        List<LogRecordData> out = new ArrayList<>(logs.size());
        for (LogRecordData log : logs) {
            out.add(redact(log, r));
        }
        return delegate.export(out);
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    @Override
    public String toString() {
        return "TracescribeLogRecordExporter{" + delegate + "}";
    }

    /** Redacts one record. Returns {@code log} itself when nothing changes. Never throws. */
    static LogRecordData redact(LogRecordData log, Redactor redactor) {
        try {
            boolean changed = false;
            Value<?> body = log.getBodyValue();
            Value<?> newBody = body;
            if (body != null && body.getType() == ValueType.STRING) {
                String text = (String) body.getValue();
                String masked = redactor.redact("log.body", text);
                if (masked != null && !masked.equals(text)) {
                    newBody = Value.of(masked);
                    changed = true;
                }
            }

            Attributes attributes = log.getAttributes();
            AttributesBuilder updated = null;
            for (Map.Entry<AttributeKey<?>, Object> e : attributes.asMap().entrySet()) {
                if (!(e.getValue() instanceof String)) {
                    continue;
                }
                String name = e.getKey().getKey();
                String key = name.startsWith(TracescribeAttributes.CONTEXT_PREFIX)
                    ? name.substring(TracescribeAttributes.CONTEXT_PREFIX.length())
                    : name;
                String value = (String) e.getValue();
                String masked = redactor.redact(key, value);
                if (masked != null && !masked.equals(value)) {
                    updated = updated != null ? updated : attributes.toBuilder();
                    updated.put(AttributeKey.stringKey(name), masked);
                    changed = true;
                }
            }
            if (!changed) {
                return log;
            }
            Attributes newAttributes = (updated != null ? updated : attributes.toBuilder()).put(REDACTED, true).build();
            return new RedactedLogRecordData(log, newBody, newAttributes);
        } catch (RuntimeException e) {
            return log;
        }
    }

    /** A copy of a log record with a new body and attributes. */
    @SuppressWarnings("deprecation") // LogRecordData.getBody() is deprecated but still abstract
    private static final class RedactedLogRecordData implements LogRecordData {
        private final LogRecordData delegate;
        private final Value<?> body;
        private final Attributes attributes;

        RedactedLogRecordData(LogRecordData delegate, Value<?> body, Attributes attributes) {
            this.delegate = delegate;
            this.body = body;
            this.attributes = attributes;
        }

        @Override
        public Resource getResource() {
            return delegate.getResource();
        }

        @Override
        public InstrumentationScopeInfo getInstrumentationScopeInfo() {
            return delegate.getInstrumentationScopeInfo();
        }

        @Override
        public long getTimestampEpochNanos() {
            return delegate.getTimestampEpochNanos();
        }

        @Override
        public long getObservedTimestampEpochNanos() {
            return delegate.getObservedTimestampEpochNanos();
        }

        @Override
        public SpanContext getSpanContext() {
            return delegate.getSpanContext();
        }

        @Override
        public Severity getSeverity() {
            return delegate.getSeverity();
        }

        @Override
        public String getSeverityText() {
            return delegate.getSeverityText();
        }

        @Override
        public Body getBody() {
            return body != null && body.getType() == ValueType.STRING ? Body.string((String) body.getValue()) : delegate.getBody();
        }

        @Override
        public Value<?> getBodyValue() {
            return body;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return delegate.getTotalAttributeCount() + attributes.size() - delegate.getAttributes().size();
        }

        @Override
        public String getEventName() {
            return delegate.getEventName();
        }
    }
}
