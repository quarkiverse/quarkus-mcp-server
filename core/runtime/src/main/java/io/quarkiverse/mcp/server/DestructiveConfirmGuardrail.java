package io.quarkiverse.mcp.server;

import io.quarkus.runtime.BlockingOperationControl;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Context;
import io.vertx.core.Vertx;

/**
 * An input guardrail that asks the user to confirm a call of a tool that is marked as destructive.
 * <p>
 * A tool is considered destructive if its {@link ToolManager.ToolAnnotations#destructiveHint()} is {@code true} and its
 * {@link ToolManager.ToolAnnotations#readOnlyHint()} is {@code false}. Tools without annotations are not considered
 * destructive.
 * <p>
 * The guardrail can be enabled for a server with the
 * {@code quarkus.mcp.server.tools.destructive-confirm.enabled} config property, or declared on a specific tool with
 * {@link ToolGuardrails#input()}.
 */
public class DestructiveConfirmGuardrail implements ToolInputGuardrail {

    static final String KEY = "destructiveConfirm";

    @Override
    public Uni<Void> applyAsync(ToolInputContext context) {
        if (!isDestructive(context.getTool())) {
            return Uni.createFrom().voidItem();
        }
        Elicitation elicitation = context.getElicitation();
        if (!elicitation.isFormModeSupported()) {
            throw new ToolCallException(
                    "Tool needs user confirmation, but the client does not support elicitation");
        }
        if (elicitation.isServerInitiatedRequestSupported()) {
            return confirmStatefully(confirmation(elicitation, context));
        }
        if (elicitation.inputResponses().isEmpty()) {
            throw elicitation.inputRequired()
                    .addElicitationRequest(KEY, confirmation(elicitation, context))
                    .build();
        }
        check(elicitation.inputResponses().getElicitationResponse(KEY));
        return Uni.createFrom().voidItem();
    }

    private static boolean isDestructive(ToolManager.ToolInfo tool) {
        return tool.annotations()
                .map(annotations -> annotations.destructiveHint() && !annotations.readOnlyHint())
                .orElse(false);
    }

    private static Uni<Void> confirmStatefully(ElicitationRequest request) {
        Uni<ElicitationResponse> response = request.send();
        if (BlockingOperationControl.isBlockingAllowed()) {
            // A blocking tool must continue on its original worker or virtual thread.
            return Uni.createFrom().<Void> item(() -> {
                check(response.await().indefinitely());
                return null;
            }).onFailure(TimeoutException.class).transform(DestructiveConfirmGuardrail::timedOut);
        }
        Context context = Vertx.currentContext();
        Uni<ElicitationResponse> resumed = response;
        if (context != null) {
            // Resume downstream work on the tool's original event-loop context.
            resumed = response.emitOn(command -> context.runOnContext(ignored -> command.run()));
        }
        return resumed
                .onFailure(TimeoutException.class).transform(DestructiveConfirmGuardrail::timedOut)
                .invoke(DestructiveConfirmGuardrail::check)
                .replaceWithVoid();
    }

    private static ToolCallException timedOut(Throwable cause) {
        return new ToolCallException("User confirmation timed out", cause);
    }

    private static ElicitationRequest confirmation(Elicitation elicitation, ToolInputContext context) {
        String toolName = context.getTool().name();
        int length = toolName.codePointCount(0, toolName.length());
        String name = toolName.substring(0, toolName.offsetByCodePoints(0, Math.min(128, length)))
                .replaceAll("\\p{C}", "?");
        String message = "Allow destructive tool '" + name + (length > 128 ? "..." : "") + "' to be called?";
        return elicitation.requestBuilder()
                .setMessage(message)
                .addSchemaProperty("confirm", new ElicitationRequest.BooleanSchema(true))
                .build();
    }

    private static void check(ElicitationResponse response) {
        if (response == null || !response.actionAccepted()
                || !Boolean.TRUE.equals(response.content().asMap().get("confirm"))) {
            throw new ToolCallException("User declined");
        }
    }

}
