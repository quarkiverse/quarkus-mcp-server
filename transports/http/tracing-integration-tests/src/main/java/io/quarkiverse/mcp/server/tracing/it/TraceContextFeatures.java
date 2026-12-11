package io.quarkiverse.mcp.server.tracing.it;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.quarkiverse.mcp.server.Tool;
import io.smallrye.common.annotation.NonBlocking;

/**
 * Tools that report the OpenTelemetry context they run in, as {@code traceId/spanId}.
 */
public class TraceContextFeatures {

    @Tool
    String currentSpan() {
        return format(Span.current().getSpanContext());
    }

    @NonBlocking
    @Tool
    String currentSpanNonBlocking() {
        return format(Span.current().getSpanContext());
    }

    private static String format(SpanContext spanContext) {
        return spanContext.getTraceId() + "/" + spanContext.getSpanId();
    }

}
