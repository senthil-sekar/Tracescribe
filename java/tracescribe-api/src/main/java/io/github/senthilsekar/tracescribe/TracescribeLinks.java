package io.github.senthilsekar.tracescribe;

import io.github.senthilsekar.tracescribe.semconv.TracescribeAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;

/** Helpers for causal span links. */
public final class TracescribeLinks {
    private TracescribeLinks() {
    }

    /**
     * Link attributes carrying {@code tracescribe.link.reason}, for {@code SpanBuilder.addLink(context, attributes)}.
     *
     * @param reason one of {@link io.github.senthilsekar.tracescribe.semconv.LinkReasonValues}
     */
    public static Attributes attributes(String reason) {
        return Attributes.of(AttributeKey.stringKey(TracescribeAttributes.LINK_REASON), reason);
    }
}
