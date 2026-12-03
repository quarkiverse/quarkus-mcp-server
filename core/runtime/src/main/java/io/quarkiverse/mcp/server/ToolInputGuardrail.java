package io.quarkiverse.mcp.server;

import io.quarkiverse.mcp.server.ToolManager.ToolInfo;
import io.smallrye.common.annotation.CheckReturnValue;
import io.smallrye.mutiny.Uni;
import io.vertx.core.json.JsonObject;

/**
 * Input guardrails can be used to validate and/or transform the arguments of a tool call.
 * <p>
 * Implementations must be CDI beans, or declare a public no-args constructor. In case of CDI, there must be exactly one bean
 * that has the implementation class in its set of bean types, otherwise the build fails. Qualifiers are ignored. Furthermore,
 * the context of the bean must be active during execution. If the scope is {@link jakarta.enterprise.context.Dependent} then
 * the bean instance is reused for all invocations of a given tool.
 * <p>
 * Execution of a guardrail must not block the caller thread unless blocking is allowed. An implementation class can be
 * annotated with {@link SupportedExecutionModels} to supply the list of supported execution models. If a tool declares a
 * guardrail with unsupported execution model then the build fails. By default, a guardrail should support all execution models.
 * <p>
 * An implementation can inspect the execution model of the current tool with {@link ToolInfo#executionModel()}, or use
 * {@link io.quarkus.runtime.BlockingOperationControl#isBlockingAllowed()} to detect if blocking is allowed on the current
 * thread. If blocking is not allowed but an implementation still needs to perform a blocking operation then it has to offload
 * the execution on a worker thread.
 * <p>
 * An implementation annotated with {@link GlobalGuardrail} is applied to all tools. Global input guardrails are executed
 * before the input guardrails declared on a tool.
 *
 * @see SupportedExecutionModels
 * @see GlobalGuardrail
 * @see ToolOutputGuardrail
 */
public interface ToolInputGuardrail {

    /**
     * Note that the container always calls {@link #applyAsync(ToolInputContext)} that delegates to
     * {@link #apply(ToolInputContext)} by default.
     *
     * @param context
     * @see ToolCallException
     */
    default void apply(ToolInputContext context) {
    }

    /**
     * An implementation:
     * <ul>
     * <li>should throw {@link ToolCallException} or return a {@link Uni} that emits a {@link ToolCallException} failure if
     * the validation fails,</li>
     * <li>can replace the current arguments with {@link ToolInputContext#setArguments(JsonObject)}.</li>
     * </ul>
     *
     * @param context
     * @return the uni
     * @see ToolCallException
     */
    @CheckReturnValue
    default Uni<Void> applyAsync(ToolInputContext context) {
        apply(context);
        return Uni.createFrom().voidItem();
    }

    interface ToolInputContext {

        /**
         * @return the current tool
         */
        ToolInfo getTool();

        /**
         * @return the current connection
         */
        McpConnection getConnection();

        /**
         * @return the id of the current request
         */
        RequestId getRequestId();

        /**
         * Consumers should never modify the arguments directly. Instead, a new instance of arguments should be set with
         * {@link #setArguments(JsonObject)}.
         *
         * @return the current arguments
         */
        JsonObject getArguments();

        /**
         * @return the {@code _meta} part of the message
         */
        Meta getMeta();

        /**
         * Returns the same {@link Elicitation} that a tool method gets as a parameter, built from the current request.
         * <p>
         * This is useful for guardrails that need to send an elicitation request or inspect the input responses of a
         * Multi Round-Trip Requests (MRTR) retry.
         *
         * @return the elicitation, never {@code null}
         * @see Elicitation
         */
        Elicitation getElicitation();

        /**
         * Set the current arguments.
         *
         * @param arguments must not be {@code null}
         */
        void setArguments(JsonObject arguments);

    }

}
