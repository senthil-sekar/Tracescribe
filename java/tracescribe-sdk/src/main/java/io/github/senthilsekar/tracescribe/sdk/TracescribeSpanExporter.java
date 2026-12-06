package io.github.senthilsekar.tracescribe.sdk;

import io.github.senthilsekar.tracescribe.FailureClassification;
import io.github.senthilsekar.tracescribe.FailureClassifier;
import io.github.senthilsekar.tracescribe.Redactor;
import io.github.senthilsekar.tracescribe.TracescribeRedaction;
import io.github.senthilsekar.tracescribe.semconv.FailureClassValues;
import io.github.senthilsekar.tracescribe.semconv.OutcomeStatusValues;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Wraps a {@link SpanExporter} and applies the Tracescribe conventions to every span on its way out, including spans
 * from other instrumentation (HTTP clients, JDBC, messaging):
 *
 * <ul>
 *   <li>error spans without {@code tracescribe.failure.class} get one inferred from their exception event, {@code
 *       error.type} or HTTP status code, flagged with {@code tracescribe.failure.inferred};
 *   <li>intent spans without an outcome get {@code tracescribe.outcome.status} {@code failure} or {@code unknown};
 *   <li>{@code tracescribe.context.*} string values are redacted.
 * </ul>
 *
 * <p>It works on the exported copy because OpenTelemetry Java has no stable hook for changing a span as it ends.
 * Spans recorded through {@link io.github.senthilsekar.tracescribe.Scribe} already carry all of this.
 */
public final class TracescribeSpanExporter implements SpanExporter {
    private static final AttributeKey<String> INTENT = AttributeKey.stringKey(TracescribeAttributes.INTENT);
    private static final AttributeKey<String> OUTCOME_STATUS = AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS);
    private static final AttributeKey<String> FAILURE_CLASS = AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS);
    private static final AttributeKey<String> FAILURE_REASON = AttributeKey.stringKey(TracescribeAttributes.FAILURE_REASON);
    private static final AttributeKey<Boolean> FAILURE_RETRYABLE = AttributeKey.booleanKey(TracescribeAttributes.FAILURE_RETRYABLE);
    private static final AttributeKey<Boolean> FAILURE_INFERRED = AttributeKey.booleanKey(TracescribeAttributes.FAILURE_INFERRED);
    private static final AttributeKey<Boolean> REDACTED = AttributeKey.booleanKey(TracescribeAttributes.REDACTED);
    private static final AttributeKey<List<String>> REDACTED_KEYS = AttributeKey.stringArrayKey(TracescribeAttributes.REDACTED_KEYS);
    private static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");
    private static final AttributeKey<String> EXCEPTION_TYPE = AttributeKey.stringKey("exception.type");
    private static final AttributeKey<Long> HTTP_STATUS = AttributeKey.longKey("http.response.status_code");
    private static final AttributeKey<Long> HTTP_STATUS_OLD = AttributeKey.longKey("http.status_code");
    private static final AttributeKey<String> GEN_AI_OPERATION = AttributeKey.stringKey("gen_ai.operation.name");

    private final SpanExporter delegate;
    private final Redactor redactor;

    private TracescribeSpanExporter(SpanExporter delegate, Redactor redactor) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.redactor = redactor;
    }

    /** Wraps {@code delegate}, redacting with {@link TracescribeRedaction#getDefault()}. */
    public static SpanExporter wrap(SpanExporter delegate) {
        return wrap(delegate, null);
    }

    /** Wraps {@code delegate}, redacting with {@code redactor} (the default when null). */
    public static SpanExporter wrap(SpanExporter delegate, Redactor redactor) {
        return delegate instanceof TracescribeSpanExporter ? delegate : new TracescribeSpanExporter(delegate, redactor);
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> out = new ArrayList<>(spans.size());
        for (SpanData span : spans) {
            out.add(enrich(span, redactor != null ? redactor : TracescribeRedaction.getDefault()));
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
        return "TracescribeSpanExporter{" + delegate + "}";
    }

    /** Applies the conventions to one span. Returns {@code span} itself when nothing changes. Never throws. */
    static SpanData enrich(SpanData span, Redactor redactor) {
        try {
            Attributes attributes = span.getAttributes();
            AttributesBuilder added = null;
            boolean isError = span.getStatus().getStatusCode() == StatusCode.ERROR;

            if (isError && attributes.get(FAILURE_CLASS) == null) {
                FailureClassification c = infer(span);
                added = Attributes.builder().put(FAILURE_CLASS, c.failureClass()).put(FAILURE_INFERRED, true);
                if (c.retryable() != null && attributes.get(FAILURE_RETRYABLE) == null) {
                    added.put(FAILURE_RETRYABLE, c.retryable());
                }
                String description = span.getStatus().getDescription();
                if (attributes.get(FAILURE_REASON) == null && description != null && !description.isEmpty()) {
                    added.put(FAILURE_REASON, description);
                }
            }

            if (attributes.get(INTENT) != null && attributes.get(OUTCOME_STATUS) == null) {
                added = added != null ? added : Attributes.builder();
                added.put(OUTCOME_STATUS, isError ? OutcomeStatusValues.FAILURE : OutcomeStatusValues.UNKNOWN);
            }

            List<String> redactedKeys = null;
            for (Map.Entry<AttributeKey<?>, Object> e : attributes.asMap().entrySet()) {
                String name = e.getKey().getKey();
                if (!name.startsWith(TracescribeAttributes.CONTEXT_PREFIX) || !(e.getValue() instanceof String)) {
                    continue;
                }
                String value = (String) e.getValue();
                String masked = redactor.redact(name.substring(TracescribeAttributes.CONTEXT_PREFIX.length()), value);
                if (masked != null && !masked.equals(value)) {
                    added = added != null ? added : Attributes.builder();
                    added.put(AttributeKey.stringKey(name), masked);
                    if (redactedKeys == null) {
                        redactedKeys = new ArrayList<>();
                        List<String> existing = attributes.get(REDACTED_KEYS);
                        if (existing != null) {
                            redactedKeys.addAll(existing);
                        }
                    }
                    if (!redactedKeys.contains(name)) {
                        redactedKeys.add(name);
                    }
                }
            }
            if (redactedKeys != null) {
                added.put(REDACTED, true).put(REDACTED_KEYS, redactedKeys);
            }

            if (added == null) {
                return span;
            }
            Attributes merged = attributes.toBuilder().putAll(added.build()).build();
            return new EnrichedSpanData(span, merged, span.getTotalAttributeCount() + merged.size() - attributes.size());
        } catch (RuntimeException e) {
            return span;
        }
    }

    private static FailureClassification infer(SpanData span) {
        for (EventData event : span.getEvents()) {
            if ("exception".equals(event.getName())) {
                FailureClassification c = FailureClassifier.fromExceptionType(event.getAttributes().get(EXCEPTION_TYPE));
                if (c != null) {
                    return c;
                }
            }
        }
        Attributes a = span.getAttributes();
        FailureClassification c = FailureClassifier.fromErrorType(a.get(ERROR_TYPE));
        if (c == null) {
            c = FailureClassifier.fromExceptionType(a.get(EXCEPTION_TYPE));
        }
        if (c == null) {
            Long status = a.get(HTTP_STATUS) != null ? a.get(HTTP_STATUS) : a.get(HTTP_STATUS_OLD);
            if (status != null) {
                c = FailureClassifier.fromHttpStatus(status.intValue());
            }
        }
        if (c == null && "execute_tool".equals(a.get(GEN_AI_OPERATION))) {
            c = new FailureClassification(FailureClassValues.DEPENDENCY, null);
        }
        return c != null ? c : new FailureClassification(FailureClassValues.UNKNOWN, null);
    }

    private static final class EnrichedSpanData extends DelegatingSpanData {
        private final Attributes attributes;
        private final int totalAttributeCount;

        EnrichedSpanData(SpanData delegate, Attributes attributes, int totalAttributeCount) {
            super(delegate);
            this.attributes = attributes;
            this.totalAttributeCount = totalAttributeCount;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return totalAttributeCount;
        }
    }
}
