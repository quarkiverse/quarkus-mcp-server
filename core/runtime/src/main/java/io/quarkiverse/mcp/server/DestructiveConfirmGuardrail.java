package io.quarkiverse.mcp.server;

import io.quarkus.runtime.BlockingOperationControl;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.json.JsonObject;

/**
 * An input guardrail that asks the user to confirm a call of a tool that is marked as destructive.
 * <p>
 * A tool is considered destructive if its {@link ToolManager.ToolAnnotations#destructiveHint()} is {@code true} and its
 * {@link ToolManager.ToolAnnotations#readOnlyHint()} is {@code false}. Tools without annotations are not considered
 * destructive.
 * <p>
 * The guardrail can be registered globally with the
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
            Uni<Void> confirm = Uni.createFrom().<Void> item(() -> {
                check(confirmation(elicitation, context).sendAndAwait());
                return null;
            });
            return BlockingOperationControl.isBlockingAllowed() ? confirm
                    : confirm.runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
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

    private static ElicitationRequest confirmation(Elicitation elicitation, ToolInputContext context) {
        JsonObject arguments = context.getArguments();
        String message = "Allow destructive tool '" + context.getTool().name() + "' to be called with arguments "
                + arguments + "?";
        return elicitation.requestBuilder()
                .setMessage(message)
                .addSchemaProperty("confirm", new ElicitationRequest.BooleanSchema(true))
                .build();
    }

    private static void check(ElicitationResponse response) {
        if (response == null || !response.actionAccepted()
                || !Boolean.TRUE.equals(response.content().getBoolean("confirm"))) {
            throw new ToolCallException("User declined");
        }
    }

}
