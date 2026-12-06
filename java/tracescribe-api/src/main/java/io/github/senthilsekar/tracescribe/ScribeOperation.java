package io.github.senthilsekar.tracescribe;

import io.github.senthilsekar.tracescribe.semconv.FailureClassValues;
import io.github.senthilsekar.tracescribe.semconv.OutcomeStatusValues;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.github.senthilsekar.tracescribe.semconv.TracescribeEvents;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * A business operation in flight: a span that is current until {@link #close()}. Methods are cheap no-ops on the
 * span when it isn't sampled; metrics are recorded either way. An operation closed without an outcome is marked
 * {@code unknown}, or {@code failure} if its status is error.
 *
 * <p>Close it on the thread that started it, as try-with-resources does.
 */
public final class ScribeOperation implements AutoCloseable {
    private static final AttributeKey<String> OUTCOME_STATUS = AttributeKey.stringKey(TracescribeAttributes.OUTCOME_STATUS);
    private static final AttributeKey<Boolean> OUTCOME_MATCHED = AttributeKey.booleanKey(TracescribeAttributes.OUTCOME_MATCHED);
    private static final AttributeKey<String> OUTCOME_ACTUAL = AttributeKey.stringKey(TracescribeAttributes.OUTCOME_ACTUAL);
    private static final AttributeKey<String> FAILURE_CLASS = AttributeKey.stringKey(TracescribeAttributes.FAILURE_CLASS);
    private static final AttributeKey<String> FAILURE_REASON = AttributeKey.stringKey(TracescribeAttributes.FAILURE_REASON);
    private static final AttributeKey<Boolean> FAILURE_RETRYABLE = AttributeKey.booleanKey(TracescribeAttributes.FAILURE_RETRYABLE);
    private static final AttributeKey<Boolean> FAILURE_INFERRED = AttributeKey.booleanKey(TracescribeAttributes.FAILURE_INFERRED);
    private static final AttributeKey<Boolean> REDACTED = AttributeKey.booleanKey(TracescribeAttributes.REDACTED);
    private static final AttributeKey<List<String>> REDACTED_KEYS = AttributeKey.stringArrayKey(TracescribeAttributes.REDACTED_KEYS);

    private final OpenTelemetry openTelemetry;
    private final Span span;
    private final Scope scope;
    private final String intent;
    private final long startNanos = System.nanoTime();

    private String outcomeStatus;
    private String failureClass;
    private boolean error;
    private boolean redacted;
    private List<String> redactedKeys;
    private boolean closed;

    private ScribeOperation(OpenTelemetry openTelemetry, Span span, Context parent, String intent) {
        this.openTelemetry = openTelemetry;
        this.span = span;
        this.intent = intent;
        this.scope = parent.with(span).with(Scribe.INTENT_KEY, intent).makeCurrent();
    }

    /** The underlying span. */
    public Span span() {
        return span;
    }

    /** The operation's intent. */
    public String intent() {
        return intent;
    }

    /**
     * Adds a {@code tracescribe.context.<key>} attribute: a business identifier an agent can pivot on, such as
     * {@code claim_id}. The value is redacted with {@link TracescribeRedaction#getDefault()} before it is set.
     */
    public ScribeOperation withContext(String key, Object value) {
        if (key == null || key.trim().isEmpty()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        if (value == null) {
            return this;
        }
        String attribute = TracescribeAttributes.context(key);
        String text = String.valueOf(value);
        String masked = TracescribeRedaction.getDefault().redact(key, text);
        if (masked != null && !masked.equals(text)) {
            span.setAttribute(attribute, masked);
            markRedacted(attribute);
        } else if (value instanceof Boolean) {
            span.setAttribute(AttributeKey.booleanKey(attribute), (Boolean) value);
        } else if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            span.setAttribute(AttributeKey.longKey(attribute), ((Number) value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            span.setAttribute(AttributeKey.doubleKey(attribute), ((Number) value).doubleValue());
        } else {
            span.setAttribute(attribute, text);
        }
        return this;
    }

    /** Records a {@code tracescribe.decision} event: a branch that changes what happens next. */
    public ScribeOperation decide(String name, String chosen) {
        return decide(name, chosen, null, null);
    }

    /** Records a {@code tracescribe.decision} event with the options that were not taken and why. */
    public ScribeOperation decide(String name, String chosen, Collection<String> alternatives, String rationale) {
        AttributesBuilder b = Attributes.builder()
            .put(TracescribeEvents.DECISION_NAME, Objects.requireNonNull(name, "name"))
            .put(TracescribeEvents.DECISION_CHOSEN, Objects.requireNonNull(chosen, "chosen"));
        if (alternatives != null) {
            b.put(AttributeKey.stringArrayKey(TracescribeEvents.DECISION_ALTERNATIVES), new ArrayList<>(alternatives));
        }
        if (rationale != null) {
            b.put(TracescribeEvents.DECISION_RATIONALE, rationale);
        }
        span.addEvent(TracescribeEvents.DECISION, b.build());
        return this;
    }

    /** Records a {@code tracescribe.hint} event: a note for whoever triages this operation later. */
    public ScribeOperation hint(String text) {
        span.addEvent(TracescribeEvents.HINT, Attributes.of(AttributeKey.stringKey(TracescribeEvents.HINT_TEXT), text));
        return this;
    }

    /** Marks the operation successful. */
    public void succeed() {
        succeed(null);
    }

    /** Marks the operation successful, with a short summary of what happened. */
    public void succeed(String actual) {
        setOutcome(OutcomeStatusValues.SUCCESS, true, actual);
    }

    /** Marks the operation partially successful. */
    public void partial(String actual) {
        partial(actual, null);
    }

    /** Marks the operation partially successful, with the reason. */
    public void partial(String actual, String reason) {
        setOutcome(OutcomeStatusValues.PARTIAL, false, actual);
        if (reason != null) {
            span.setAttribute(FAILURE_REASON, reason);
        }
    }

    /**
     * Records a semantic failure: the work finished without an error but produced the wrong result. The span status
     * is left alone, which is exactly what error-rate alerting misses.
     */
    public void mismatch(String actual) {
        mismatch(actual, null);
    }

    /** Records a semantic failure with the reason. See {@link #mismatch(String)}. */
    public void mismatch(String actual, String reason) {
        setOutcome(OutcomeStatusValues.FAILURE, false, actual);
        setFailureClass(FailureClassValues.SEMANTIC);
        if (reason != null) {
            span.setAttribute(FAILURE_REASON, reason);
        }
    }

    /**
     * Marks the operation failed and sets the span status to error.
     *
     * @param failureClass one of {@link FailureClassValues}
     * @param reason one line, without PII
     */
    public void fail(String failureClass, String reason) {
        fail(failureClass, reason, null, null, null);
    }

    /** Marks the operation failed, saying whether a retry could work. See {@link #fail(String, String)}. */
    public void fail(String failureClass, String reason, boolean retryable) {
        fail(failureClass, reason, retryable, null, null);
    }

    /** Marks the operation failed and records {@code exception} as an {@code exception} event. */
    public void fail(String failureClass, String reason, Throwable exception) {
        fail(failureClass, reason, null, exception, null);
    }

    /**
     * Marks the operation failed.
     *
     * @param failureClass one of {@link FailureClassValues}
     * @param reason one line, without PII
     * @param retryable whether a retry could work, or null when unknown
     * @param exception recorded as an {@code exception} event when not null
     * @param actual a short summary of what happened, or null
     */
    public void fail(String failureClass, String reason, Boolean retryable, Throwable exception, String actual) {
        setOutcome(OutcomeStatusValues.FAILURE, false, actual);
        setFailureClass(Objects.requireNonNull(failureClass, "failureClass"));
        if (reason != null) {
            span.setAttribute(FAILURE_REASON, reason);
        }
        if (retryable != null) {
            span.setAttribute(FAILURE_RETRYABLE, retryable);
        }
        if (exception != null) {
            recordException(exception);
        }
        error = true;
        span.setStatus(StatusCode.ERROR, reason == null ? "" : reason);
    }

    /**
     * Marks the operation failed from an exception. The failure class and retryability are inferred with {@link
     * FailureClassifier#fromException} and flagged with {@code tracescribe.failure.inferred}; the reason is the
     * redacted exception message.
     */
    public void fail(Throwable exception) {
        fail(exception, null);
    }

    /** Marks the operation failed from an exception, with your own reason. See {@link #fail(Throwable)}. */
    public void fail(Throwable exception, String reason) {
        Objects.requireNonNull(exception, "exception");
        FailureClassification c = FailureClassifier.fromException(exception);
        String why = reason;
        if (why == null) {
            String message = exception.getMessage();
            why = message == null
                ? exception.getClass().getSimpleName()
                : TracescribeRedaction.redactText(message, "exception.message", null);
        }
        fail(c == null ? FailureClassValues.UNKNOWN : c.failureClass(), why, c == null ? null : c.retryable(), exception, null);
        span.setAttribute(FAILURE_INFERRED, true);
    }

    /** Ends the span and leaves its context. Safe to call more than once. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (outcomeStatus == null) {
                outcomeStatus = error ? OutcomeStatusValues.FAILURE : OutcomeStatusValues.UNKNOWN;
                span.setAttribute(OUTCOME_STATUS, outcomeStatus);
            }
            if (redacted) {
                span.setAttribute(REDACTED, true);
            }
            if (redactedKeys != null) {
                span.setAttribute(REDACTED_KEYS, redactedKeys);
            }
            Instruments.record(openTelemetry, intent, outcomeStatus, failureClass, (System.nanoTime() - startNanos) / 1e9);
            span.end();
        } finally {
            scope.close();
        }
    }

    private void setOutcome(String status, boolean matched, String actual) {
        outcomeStatus = status;
        span.setAttribute(OUTCOME_STATUS, status);
        span.setAttribute(OUTCOME_MATCHED, matched);
        if (actual != null) {
            span.setAttribute(OUTCOME_ACTUAL, actual);
        }
    }

    private void setFailureClass(String value) {
        failureClass = value;
        span.setAttribute(FAILURE_CLASS, value);
    }

    private void markRedacted(String attribute) {
        redacted = true;
        if (redactedKeys == null) {
            redactedKeys = new ArrayList<>();
        }
        if (!redactedKeys.contains(attribute)) {
            redactedKeys.add(attribute);
        }
    }

    /**
     * Adds an OpenTelemetry {@code exception} event. The message is redacted, and the stack trace lists types and
     * frames only, since a standard stack trace repeats every message in the cause chain.
     */
    private void recordException(Throwable exception) {
        AttributesBuilder b = Attributes.builder().put("exception.type", exception.getClass().getName());
        String message = exception.getMessage();
        if (message != null) {
            String masked = TracescribeRedaction.redactText(message, "exception.message", null);
            b.put("exception.message", masked);
            if (!masked.equals(message)) {
                redacted = true;
            }
        }
        b.put("exception.stacktrace", stackTrace(exception));
        span.addEvent("exception", b.build());
    }

    static String stackTrace(Throwable exception) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (Throwable t = exception; t != null && depth < 8; t = t.getCause(), depth++) {
            if (depth > 0) {
                sb.append("Caused by: ");
            }
            sb.append(t.getClass().getName()).append('\n');
            for (StackTraceElement frame : t.getStackTrace()) {
                sb.append("\tat ").append(frame).append('\n');
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return sb.toString();
    }

    /** Describes an operation before it starts. Created by {@link Scribe#operation(String)}. */
    public static final class Builder {
        private final String intent;
        private String expected;
        private String description;
        private SpanKind kind = SpanKind.INTERNAL;
        private Context parent;
        private final List<SpanContext> links = new ArrayList<>();
        private final List<Attributes> linkAttributes = new ArrayList<>();

        Builder(String intent) {
            if (intent == null || intent.trim().isEmpty()) {
                throw new IllegalArgumentException("intent must not be blank");
            }
            this.intent = intent;
        }

        /** What a correct result looks like, stated before the work runs. */
        public Builder expected(String value) {
            expected = value;
            return this;
        }

        /** A one-sentence description of what the operation is trying to achieve. */
        public Builder description(String value) {
            description = value;
            return this;
        }

        /** The span kind; {@link SpanKind#INTERNAL} by default. */
        public Builder kind(SpanKind value) {
            kind = Objects.requireNonNull(value, "kind");
            return this;
        }

        /** The parent context; the current context by default. */
        public Builder parent(Context value) {
            parent = Objects.requireNonNull(value, "parent");
            return this;
        }

        /**
         * Links this operation to another span, with a {@code tracescribe.link.reason} such as {@code caused_by} or
         * {@code retry_of} ({@link io.github.senthilsekar.tracescribe.semconv.LinkReasonValues}).
         */
        public Builder link(SpanContext context, String reason) {
            links.add(Objects.requireNonNull(context, "context"));
            linkAttributes.add(reason == null ? Attributes.empty() : TracescribeLinks.attributes(reason));
            return this;
        }

        /** Starts the operation and makes it current. Close it with try-with-resources. */
        public ScribeOperation start() {
            OpenTelemetry otel = Scribe.openTelemetry();
            Context parentContext = parent != null ? parent : Context.current();
            SpanBuilder sb = otel.getTracer(Scribe.INSTRUMENTATION_NAME, TracescribeAttributes.SCHEMA_VERSION_VALUE)
                .spanBuilder(intent)
                .setSpanKind(kind)
                .setParent(parentContext)
                .setAttribute(TracescribeAttributes.INTENT, intent)
                .setAttribute(TracescribeAttributes.SCHEMA_VERSION, TracescribeAttributes.SCHEMA_VERSION_VALUE);
            if (description != null) {
                sb.setAttribute(TracescribeAttributes.INTENT_DESCRIPTION, description);
            }
            if (expected != null) {
                sb.setAttribute(TracescribeAttributes.OUTCOME_EXPECTED, expected);
            }
            for (int i = 0; i < links.size(); i++) {
                sb.addLink(links.get(i), linkAttributes.get(i));
            }
            return new ScribeOperation(otel, sb.startSpan(), parentContext, intent);
        }

        /**
         * Runs {@code body} inside the operation and returns its result. Returning records success unless the body
         * recorded another outcome; an exception or error is recorded as a failure with an inferred class, then
         * rethrown.
         */
        public <T, E extends Exception> T call(ScribeCallable<T, E> body) throws E {
            Objects.requireNonNull(body, "body");
            ScribeOperation op = start();
            try {
                T result = body.call(op);
                if (op.outcomeStatus == null) {
                    op.succeed();
                }
                return result;
            } catch (Exception | Error e) {
                if (op.outcomeStatus == null) {
                    op.fail(e);
                }
                throw e;
            } finally {
                op.close();
            }
        }

        /** Runs {@code body} inside the operation. See {@link #call(ScribeCallable)}. */
        public <E extends Exception> void run(ScribeRunnable<E> body) throws E {
            Objects.requireNonNull(body, "body");
            call(op -> {
                body.run(op);
                return null;
            });
        }
    }
}
