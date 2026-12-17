package io.quarkiverse.mcp.server.runtime;

import io.quarkiverse.mcp.server.runtime.tracing.McpRequestInfo;

public interface McpTracingSpan {

    /**
     * Returns request info, or null if tracing is inactive.
     */
    McpRequestInfo requestInfo();

    /**
     * Ends the span. Safe to call even if tracing is inactive.
     */
    void end(Throwable error);

    /**
     * Makes the span the current OpenTelemetry context, so that the code that handles the request (e.g. a tool method) runs
     * in it. Safe to call even if tracing is inactive.
     *
     * @return the activation to close once the request is handled, never {@code null}
     */
    default Activation makeCurrent() {
        return Activation.NOOP;
    }

    /**
     * The activation returned by {@link #makeCurrent()}.
     */
    interface Activation extends AutoCloseable {

        Activation NOOP = new Activation() {
            @Override
            public void close() {
            }
        };

        @Override
        void close();
    }

    McpTracingSpan NOOP = new McpTracingSpan() {
        @Override
        public McpRequestInfo requestInfo() {
            return null;
        }

        @Override
        public void end(Throwable error) {
        }
    };
}
