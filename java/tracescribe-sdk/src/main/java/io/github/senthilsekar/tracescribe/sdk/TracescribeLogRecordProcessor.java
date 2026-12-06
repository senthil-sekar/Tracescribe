package io.github.senthilsekar.tracescribe.sdk;

import io.github.senthilsekar.tracescribe.Scribe;
import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;

/**
 * Tags each log record with the {@code tracescribe.intent} of the operation it was written in, so an agent can fetch
 * every log line for a failing business operation without knowing trace ids. Register it before the processor that
 * exports ({@code SdkLoggerProviderBuilder.addLogRecordProcessorFirst}); {@link TracescribeAutoConfiguration} does.
 */
public final class TracescribeLogRecordProcessor implements LogRecordProcessor {
    private static final AttributeKey<String> INTENT = AttributeKey.stringKey(TracescribeAttributes.INTENT);

    @Override
    public void onEmit(Context context, ReadWriteLogRecord logRecord) {
        String intent = Scribe.intent(context);
        if (intent != null && logRecord.getAttribute(INTENT) == null) {
            logRecord.setAttribute(INTENT, intent);
        }
    }

    @Override
    public String toString() {
        return "TracescribeLogRecordProcessor";
    }
}
